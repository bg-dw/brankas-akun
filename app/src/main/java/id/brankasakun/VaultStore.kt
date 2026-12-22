package id.brankasakun

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AccountItem(
    val id: String = UUID.randomUUID().toString(),
    var service: String,
    var url: String = "",
    var username: String,
    var password: String,
    var category: String = "",
    var note: String = "",
    var updatedAt: Long = System.currentTimeMillis()
)

data class VaultFile(
    val version: Int = 1,
    var email: String,
    var createdAt: Long,
    var updatedAt: Long,
    var iterations: Int,
    var masterSalt: ByteArray,
    var masterWrapped: VaultCrypto.Encrypted,
    var recoveryWrapped: VaultCrypto.Encrypted,
    var vaultIv: ByteArray,
    var vaultCiphertext: ByteArray
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("format", "brankas-akun")
        put("version", version)
        put("email", email)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        put("kdf", "PBKDF2WithHmacSHA256")
        put("iterations", iterations)
        put("masterSalt", VaultCrypto.encode(masterSalt))
        put("masterWrappedIv", VaultCrypto.encode(masterWrapped.iv))
        put("masterWrappedKey", VaultCrypto.encode(masterWrapped.ciphertext))
        put("recoveryWrappedIv", VaultCrypto.encode(recoveryWrapped.iv))
        put("recoveryWrappedKey", VaultCrypto.encode(recoveryWrapped.ciphertext))
        put("vaultIv", VaultCrypto.encode(vaultIv))
        put("vaultCiphertext", VaultCrypto.encode(vaultCiphertext))
    }

    companion object {
        fun fromJson(json: JSONObject): VaultFile {
            require(json.optString("format") == "brankas-akun") { "Format backup tidak dikenali" }
            require(json.optInt("version") == 1) { "Versi backup belum didukung" }
            return VaultFile(
                version = 1,
                email = json.getString("email"),
                createdAt = json.optLong("createdAt"),
                updatedAt = json.optLong("updatedAt"),
                iterations = json.getInt("iterations"),
                masterSalt = VaultCrypto.decode(json.getString("masterSalt")),
                masterWrapped = VaultCrypto.Encrypted(
                    VaultCrypto.decode(json.getString("masterWrappedIv")),
                    VaultCrypto.decode(json.getString("masterWrappedKey"))
                ),
                recoveryWrapped = VaultCrypto.Encrypted(
                    VaultCrypto.decode(json.getString("recoveryWrappedIv")),
                    VaultCrypto.decode(json.getString("recoveryWrappedKey"))
                ),
                vaultIv = VaultCrypto.decode(json.getString("vaultIv")),
                vaultCiphertext = VaultCrypto.decode(json.getString("vaultCiphertext"))
            )
        }
    }
}

class VaultStore(private val context: Context) {
    private val vaultFile = File(context.filesDir, "vault.brankas.json")
    private val pinFile = File(context.filesDir, "pin-local.json")
    val backupDir = File(context.filesDir, "backups").apply { mkdirs() }
    val scheduledBackupFile = File(backupDir, "backup-terbaru.brankasbackup")

    fun exists(): Boolean = vaultFile.exists()
    fun readVault(): VaultFile = VaultFile.fromJson(JSONObject(vaultFile.readText()))
    fun readVaultBytes(): ByteArray = vaultFile.readBytes()
    fun writeVault(vault: VaultFile) = writeAtomically(vaultFile, vault.toJson().toString(2).toByteArray())
    fun writeVaultBytes(bytes: ByteArray) {
        // Validate before replacing the active vault.
        VaultFile.fromJson(JSONObject(bytes.toString(Charsets.UTF_8)))
        writeAtomically(vaultFile, bytes)
    }

    fun encryptAccounts(vault: VaultFile, vaultKey: ByteArray, accounts: List<AccountItem>) {
        val array = JSONArray()
        accounts.forEach { a ->
            array.put(JSONObject().apply {
                put("id", a.id); put("service", a.service); put("url", a.url)
                put("username", a.username); put("password", a.password)
                put("category", a.category); put("note", a.note); put("updatedAt", a.updatedAt)
            })
        }
        val plain = JSONObject().put("accounts", array).toString().toByteArray(Charsets.UTF_8)
        val encrypted = VaultCrypto.encrypt(vaultKey, plain, VAULT_AAD)
        vault.vaultIv = encrypted.iv
        vault.vaultCiphertext = encrypted.ciphertext
        vault.updatedAt = System.currentTimeMillis()
    }

    fun decryptAccounts(vault: VaultFile, vaultKey: ByteArray): MutableList<AccountItem> {
        val plain = VaultCrypto.decrypt(vaultKey, vault.vaultIv, vault.vaultCiphertext, VAULT_AAD)
        val array = JSONObject(plain.toString(Charsets.UTF_8)).optJSONArray("accounts") ?: JSONArray()
        return MutableList(array.length()) { i ->
            val o = array.getJSONObject(i)
            AccountItem(
                id = o.optString("id", UUID.randomUUID().toString()),
                service = o.optString("service"), url = o.optString("url"),
                username = o.optString("username"), password = o.optString("password"),
                category = o.optString("category"), note = o.optString("note"),
                updatedAt = o.optLong("updatedAt")
            )
        }
    }

    fun hasPin(): Boolean = pinFile.exists()

    fun savePin(pin: CharArray, vaultKey: ByteArray) {
        val salt = VaultCrypto.randomBytes(32)
        val hash = VaultCrypto.hashSecret(pin, salt, VaultCrypto.PIN_ITERATIONS)
        val key = getOrCreateKeyStoreKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val wrapped = cipher.doFinal(vaultKey)
        val json = JSONObject().apply {
            put("version", 1)
            put("iterations", VaultCrypto.PIN_ITERATIONS)
            put("salt", VaultCrypto.encode(salt))
            put("hash", VaultCrypto.encode(hash))
            put("wrappedIv", VaultCrypto.encode(cipher.iv))
            put("wrappedKey", VaultCrypto.encode(wrapped))
            put("failures", 0)
            put("lockedUntil", 0L)
        }
        writeAtomically(pinFile, json.toString().toByteArray())
    }

    sealed class PinResult {
        data class Success(val vaultKey: ByteArray) : PinResult()
        data class Wrong(val failures: Int, val lockedUntil: Long, val disabled: Boolean) : PinResult()
        data class Locked(val lockedUntil: Long) : PinResult()
        object Missing : PinResult()
    }

    fun unlockWithPin(pin: CharArray): PinResult {
        if (!pinFile.exists()) return PinResult.Missing
        val json = JSONObject(pinFile.readText())
        val now = System.currentTimeMillis()
        val lockedUntil = json.optLong("lockedUntil")
        if (lockedUntil > now) return PinResult.Locked(lockedUntil)
        val salt = VaultCrypto.decode(json.getString("salt"))
        val expected = VaultCrypto.decode(json.getString("hash"))
        val actual = VaultCrypto.hashSecret(pin, salt, json.getInt("iterations"))
        if (!VaultCrypto.constantTimeEquals(expected, actual)) {
            val failures = json.optInt("failures") + 1
            if (failures >= 10) {
                disablePin()
                return PinResult.Wrong(failures, 0, true)
            }
            val delaySeconds = when {
                failures < 3 -> 0L
                failures == 3 -> 30L
                failures == 4 -> 60L
                failures == 5 -> 120L
                failures == 6 -> 300L
                failures == 7 -> 600L
                failures == 8 -> 900L
                else -> 1800L
            }
            val until = now + delaySeconds * 1000
            json.put("failures", failures); json.put("lockedUntil", until)
            writeAtomically(pinFile, json.toString().toByteArray())
            return PinResult.Wrong(failures, until, false)
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, getOrCreateKeyStoreKey(),
            GCMParameterSpec(128, VaultCrypto.decode(json.getString("wrappedIv")))
        )
        val vaultKey = cipher.doFinal(VaultCrypto.decode(json.getString("wrappedKey")))
        json.put("failures", 0); json.put("lockedUntil", 0L)
        writeAtomically(pinFile, json.toString().toByteArray())
        return PinResult.Success(vaultKey)
    }

    fun disablePin() {
        pinFile.delete()
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKeyStoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun writeAtomically(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { it.write(bytes); it.flush() }
        if (!tmp.renameTo(file)) {
            file.outputStream().use { it.write(bytes) }
            tmp.delete()
        }
    }

    companion object {
        private const val KEY_ALIAS = "brankas_akun_pin_wrap_key"
        val VAULT_AAD = "brankas-akun-vault-v1".toByteArray(Charsets.UTF_8)
    }
}

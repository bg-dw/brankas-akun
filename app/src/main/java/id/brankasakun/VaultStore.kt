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
    /**
     * Salinan dalam vault untuk dikerjakan thread latar, supaya
     * penguncian/penyimpanan lain tidak memutasi objek yang sedang dibaca.
     *
     * @return salinan vault dengan byte array tersendiri.
     */
    fun snapshot(): VaultFile = VaultFile(
        version = version, email = email, createdAt = createdAt,
        updatedAt = updatedAt, iterations = iterations,
        masterSalt = masterSalt.copyOf(),
        masterWrapped = VaultCrypto.Encrypted(
            masterWrapped.iv.copyOf(), masterWrapped.ciphertext.copyOf()
        ),
        recoveryWrapped = VaultCrypto.Encrypted(
            recoveryWrapped.iv.copyOf(), recoveryWrapped.ciphertext.copyOf()
        ),
        vaultIv = vaultIv.copyOf(), vaultCiphertext = vaultCiphertext.copyOf()
    )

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
        /**
         * Baca dan validasi file vault/backup. Batas iterasi dan ukuran
         * bidang mencegah file backup jahat membuat aplikasi menggantung
         * (iterasi PBKDF2 raksasa) atau menerima parameter kripto lemah.
         *
         * @param json isi file vault/backup.
         * @return vault yang tervalidasi bentuknya.
         */
        fun fromJson(json: JSONObject): VaultFile {
            require(json.optString("format") == "brankas-akun") { "Format backup tidak dikenali" }
            require(json.optInt("version") == 1) { "Versi backup belum didukung" }
            val iterations = json.getInt("iterations")
            require(iterations in 10_000..2_000_000) { "Parameter enkripsi backup tidak wajar" }
            val email = json.getString("email")
            require(email.isNotBlank()) { "Email backup kosong" }
            val masterSalt = VaultCrypto.decode(json.getString("masterSalt"))
            require(masterSalt.size in 16..64) { "Salt backup tidak wajar" }
            val masterWrapped = VaultCrypto.Encrypted(
                VaultCrypto.decode(json.getString("masterWrappedIv")),
                VaultCrypto.decode(json.getString("masterWrappedKey"))
            )
            val recoveryWrapped = VaultCrypto.Encrypted(
                VaultCrypto.decode(json.getString("recoveryWrappedIv")),
                VaultCrypto.decode(json.getString("recoveryWrappedKey"))
            )
            // Bungkusan kunci = 32 byte kunci + 16 byte tag GCM, IV 12 byte.
            require(masterWrapped.iv.size == 12 && masterWrapped.ciphertext.size == 48) {
                "Bungkusan kunci master tidak wajar"
            }
            require(recoveryWrapped.iv.size == 12 && recoveryWrapped.ciphertext.size == 48) {
                "Bungkusan recovery key tidak wajar"
            }
            val vaultIv = VaultCrypto.decode(json.getString("vaultIv"))
            require(vaultIv.size == 12) { "Isi backup tidak wajar" }
            return VaultFile(
                version = 1,
                email = email,
                createdAt = json.optLong("createdAt"),
                updatedAt = json.optLong("updatedAt"),
                iterations = iterations,
                masterSalt = masterSalt,
                masterWrapped = masterWrapped,
                recoveryWrapped = recoveryWrapped,
                vaultIv = vaultIv,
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

    /** @return vault lokal terbaca dengan batas ukuran streaming. */
    fun readVault(): VaultFile =
        VaultFile.fromJson(JSONObject(readVaultBytes().toString(Charsets.UTF_8)))

    /** @return byte vault lokal, ditolak streaming bila melewati batas wajar. */
    fun readVaultBytes(): ByteArray = vaultFile.inputStream().use {
        readBytesCapped(it, MAX_VAULT_BYTES, "Berkas brankas")
    }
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

    /**
     * Waktu berakhirnya jeda lockout PIN yang sedang berjalan, dibaca
     * tanpa mencoba PIN, untuk tampilan hitung mundur di layar buka.
     *
     * @return epoch ms berakhirnya lockout, atau 0 bila tidak terkunci.
     */
    fun pinLockedUntil(): Long {
        if (!pinFile.exists()) return 0L
        return runCatching {
            JSONObject(
                pinFile.inputStream().use {
                    readBytesCapped(it, MAX_PIN_FILE_BYTES, "Berkas PIN")
                }.toString(Charsets.UTF_8)
            ).optLong("lockedUntil")
        }.getOrDefault(0L)
    }

    /**
     * Simpan PIN format v2: kunci vault dibungkus kunci turunan PIN lalu
     * dibungkus lagi kunci Android Keystore. Hash PIN tidak disimpan;
     * PIN salah terdeteksi dari tag GCM lapisan dalam.
     *
     * @param pin PIN 6 digit pengguna.
     * @param vaultKey kunci vault yang sedang terbuka.
     */
    fun savePin(pin: CharArray, vaultKey: ByteArray) {
        val salt = VaultCrypto.randomBytes(32)
        val inner = VaultCrypto.pinWrapKey(pin, salt, VaultCrypto.PIN_ITERATIONS, vaultKey)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKeyStoreKey())
        val wrapped = cipher.doFinal(inner.ciphertext)
        val json = JSONObject().apply {
            put("version", 2)
            put("iterations", VaultCrypto.PIN_ITERATIONS)
            put("salt", VaultCrypto.encode(salt))
            put("innerIv", VaultCrypto.encode(inner.iv))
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

    /**
     * Coba buka kunci vault dengan PIN, dengan lockout bertingkat dan
     * penonaktifan sesudah 10 kali salah. Format v1 lama (hash PIN +
     * bungkusan Keystore saja) tetap diterima sekali lalu otomatis
     * ditulis ulang sebagai v2. Bila kunci Keystore sudah tidak valid
     * (mis. kunci layar HP diganti), PIN dinonaktifkan dan pengguna
     * diarahkan memakai master password.
     *
     * @param pin PIN yang dimasukkan pengguna.
     * @return hasil percobaan membuka PIN.
     */
    fun unlockWithPin(pin: CharArray): PinResult {
        if (!pinFile.exists()) return PinResult.Missing
        val json = runCatching {
            JSONObject(
                pinFile.inputStream().use {
                    readBytesCapped(it, MAX_PIN_FILE_BYTES, "Berkas PIN")
                }.toString(Charsets.UTF_8)
            )
        }.getOrNull() ?: run { disablePin(); return PinResult.Missing }
        // Parameter di luar rentang wajar berarti berkas rusak/jahat:
        // PIN dinonaktifkan, pengguna masuk dengan master password.
        val paramsOk = runCatching {
            pinParamsValid(
                version = json.optInt("version"),
                iterations = json.getInt("iterations"),
                saltSize = VaultCrypto.decode(json.getString("salt")).size,
                innerIvSize = if (json.optInt("version") >= 2) {
                    VaultCrypto.decode(json.getString("innerIv")).size
                } else 0,
                wrappedIvSize = VaultCrypto.decode(json.getString("wrappedIv")).size,
                wrappedKeySize = VaultCrypto.decode(json.getString("wrappedKey")).size,
                hashSize = if (json.optInt("version") >= 2) 0 else {
                    VaultCrypto.decode(json.getString("hash")).size
                }
            )
        }.getOrDefault(false)
        if (!paramsOk) {
            disablePin()
            return PinResult.Missing
        }
        val now = System.currentTimeMillis()
        val lockedUntil = json.optLong("lockedUntil")
        if (lockedUntil > now) return PinResult.Locked(lockedUntil)
        val vaultKey = try {
            val outer = keyStoreDecrypt(
                VaultCrypto.decode(json.getString("wrappedIv")),
                VaultCrypto.decode(json.getString("wrappedKey"))
            )
            if (json.optInt("version") >= 2) {
                VaultCrypto.pinUnwrapKey(
                    pin,
                    VaultCrypto.decode(json.getString("salt")),
                    json.getInt("iterations"),
                    VaultCrypto.Encrypted(VaultCrypto.decode(json.getString("innerIv")), outer)
                )
            } else {
                // Format v1: verifikasi hash PIN, lalu migrasi ke v2.
                val expected = VaultCrypto.decode(json.getString("hash"))
                val actual = VaultCrypto.hashSecret(
                    pin, VaultCrypto.decode(json.getString("salt")), json.getInt("iterations")
                )
                if (!VaultCrypto.constantTimeEquals(expected, actual)) {
                    outer.fill(0)
                    return registerPinFailure(json, now)
                }
                outer
            }
        } catch (e: javax.crypto.AEADBadTagException) {
            // Tag GCM lapisan PIN gagal = PIN salah (format v2).
            return registerPinFailure(json, now)
        } catch (e: Exception) {
            // Kunci Keystore hilang/tidak valid atau file PIN rusak:
            // PIN tidak akan pernah bisa dibuka lagi, nonaktifkan saja.
            disablePin()
            return PinResult.Missing
        }
        if (json.optInt("version") >= 2) {
            json.put("failures", 0); json.put("lockedUntil", 0L)
            writeAtomically(pinFile, json.toString().toByteArray())
        } else {
            savePin(pin, vaultKey)
        }
        return PinResult.Success(vaultKey)
    }

    /**
     * Catat satu kegagalan PIN: naikkan hitungan, terapkan jeda lockout
     * bertingkat, dan nonaktifkan PIN pada kegagalan ke-10.
     *
     * @param json isi file PIN saat ini.
     * @param now waktu sekarang dalam milidetik.
     * @return hasil Wrong untuk ditampilkan ke pengguna.
     */
    private fun registerPinFailure(json: JSONObject, now: Long): PinResult {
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

    /**
     * Dekripsi lapisan luar bungkusan PIN memakai kunci Android Keystore.
     *
     * @param iv IV GCM lapisan Keystore.
     * @param ciphertext ciphertext lapisan Keystore.
     * @return plaintext lapisan Keystore (ciphertext lapisan PIN pada v2,
     *   kunci vault pada v1).
     */
    private fun keyStoreDecrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKeyStoreKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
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

    /**
     * Tulis file lewat berkas sementara + fsync + rename, supaya mati
     * listrik di tengah penulisan tidak meninggalkan vault setengah jadi.
     *
     * @param file file tujuan.
     * @param bytes isi baru file.
     */
    private fun writeAtomically(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        // Nama sementara unik: dua penulisan bersamaan tidak saling menimpa.
        val tmp = File(file.parentFile, file.name + "." + UUID.randomUUID() + ".tmp")
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                java.io.FileOutputStream(file).use { out ->
                    out.write(bytes)
                    out.flush()
                    out.fd.sync()
                }
            }
            syncDirectory(file.parentFile)
        } finally {
            tmp.delete()
        }
    }

    companion object {
        private const val KEY_ALIAS = "brankas_akun_pin_wrap_key"
        val VAULT_AAD = "brankas-akun-vault-v1".toByteArray(Charsets.UTF_8)

        /** Batas wajar berkas vault lokal/backup saat dibaca streaming. */
        const val MAX_VAULT_BYTES = 32L * 1024 * 1024

        /** Batas wajar berkas PIN lokal saat dibaca streaming. */
        private const val MAX_PIN_FILE_BYTES = 64L * 1024

        /**
         * Fsync direktori sesudah rename supaya nama berkas baru ikut
         * bertahan bila listrik mati; kegagalan diabaikan karena isi
         * berkasnya sendiri sudah di-fsync.
         *
         * @param dir direktori yang disinkronkan, boleh null.
         */
        fun syncDirectory(dir: File?) {
            if (dir == null) return
            runCatching {
                val fd = android.system.Os.open(
                    dir.absolutePath, android.system.OsConstants.O_RDONLY, 0
                )
                try {
                    android.system.Os.fsync(fd)
                } finally {
                    android.system.Os.close(fd)
                }
            }
        }
    }

    // KEY_ALIAS dan VAULT_AAD tinggal di companion object di atas.
}

package id.brankasakun

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object VaultCrypto {
    const val MASTER_ITERATIONS = 600_000
    const val PIN_ITERATIONS = 120_000
    private const val GCM_TAG_BITS = 128
    private val PIN_WRAP_AAD = "brankas-akun-pin-wrap-v2".toByteArray(Charsets.UTF_8)
    private val random = SecureRandom()

    data class Encrypted(val iv: ByteArray, val ciphertext: ByteArray)

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun deriveKey(secret: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(secret, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray? = null): Encrypted {
        val iv = randomBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        return Encrypted(iv, cipher.doFinal(plaintext))
    }

    fun decrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray, aad: ByteArray? = null): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    fun wrapKey(kek: ByteArray, vaultKey: ByteArray, aad: String): Encrypted =
        encrypt(kek, vaultKey, aad.toByteArray(Charsets.UTF_8))

    fun unwrapKey(kek: ByteArray, encrypted: Encrypted, aad: String): ByteArray {
        val key = decrypt(kek, encrypted.iv, encrypted.ciphertext, aad.toByteArray(Charsets.UTF_8))
        require(key.size == 32) { "Kunci brankas tidak valid" }
        return key
    }

    fun hashSecret(secret: CharArray, salt: ByteArray, iterations: Int): ByteArray =
        deriveKey(secret, salt, iterations)

    /**
     * Bungkus kunci vault dengan kunci turunan PIN (lapisan dalam PIN v2).
     * Hasilnya masih dibungkus lagi kunci Android Keystore oleh VaultStore,
     * sehingga file PIN saja tidak cukup dan Keystore saja tidak cukup:
     * penyerang yang menguasai file + Keystore tetap harus menebak PIN
     * dengan biaya PBKDF2 per tebakan. PIN yang salah terdeteksi dari
     * kegagalan tag GCM, jadi hash PIN tidak perlu disimpan lagi.
     *
     * @param pin PIN 6 digit pengguna.
     * @param salt salt acak khusus PIN.
     * @param iterations iterasi PBKDF2 untuk turunan PIN.
     * @param vaultKey kunci vault yang dibungkus.
     * @return IV + ciphertext bungkusan lapisan PIN.
     */
    fun pinWrapKey(pin: CharArray, salt: ByteArray, iterations: Int, vaultKey: ByteArray): Encrypted {
        val kek = deriveKey(pin, salt, iterations)
        return try {
            encrypt(kek, vaultKey, PIN_WRAP_AAD)
        } finally {
            kek.fill(0)
        }
    }

    /**
     * Buka bungkusan lapisan PIN; melempar pengecualian bila PIN salah.
     *
     * @param pin PIN yang dimasukkan pengguna.
     * @param salt salt acak khusus PIN.
     * @param iterations iterasi PBKDF2 untuk turunan PIN.
     * @param encrypted IV + ciphertext dari [pinWrapKey].
     * @return kunci vault.
     */
    fun pinUnwrapKey(pin: CharArray, salt: ByteArray, iterations: Int, encrypted: Encrypted): ByteArray {
        val kek = deriveKey(pin, salt, iterations)
        return try {
            val key = decrypt(kek, encrypted.iv, encrypted.ciphertext, PIN_WRAP_AAD)
            require(key.size == 32) { "Kunci brankas tidak valid" }
            key
        } finally {
            kek.fill(0)
        }
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun decode(value: String): ByteArray = Base64.getDecoder().decode(value)

    fun formatRecoveryKey(bytes: ByteArray): String =
        bytes.joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")

    fun parseRecoveryKey(value: String): ByteArray {
        val hex = value.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        require(hex.length == 64) { "Recovery key harus 64 karakter heksadesimal" }
        return ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    fun generatePassword(length: Int = 20): String {
        val lower = "abcdefghijkmnopqrstuvwxyz"
        val upper = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        val digits = "23456789"
        val symbols = "!@#$%^&*()-_=+"
        val all = lower + upper + digits + symbols
        val chars = mutableListOf(
            lower[random.nextInt(lower.length)],
            upper[random.nextInt(upper.length)],
            digits[random.nextInt(digits.length)],
            symbols[random.nextInt(symbols.length)]
        )
        while (chars.size < length) chars += all[random.nextInt(all.length)]
        chars.shuffle(random)
        return chars.joinToString("")
    }
}

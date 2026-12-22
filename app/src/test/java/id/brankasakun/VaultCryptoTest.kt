package id.brankasakun

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VaultCryptoTest {
    @Test
    fun vaultEncryptionRoundTrip() {
        val key = VaultCrypto.randomBytes(32)
        val plain = "data uji bukan kredensial asli".toByteArray()
        val encrypted = VaultCrypto.encrypt(key, plain, "aad".toByteArray())
        assertArrayEquals(plain, VaultCrypto.decrypt(key, encrypted.iv, encrypted.ciphertext, "aad".toByteArray()))
    }

    @Test
    fun masterPasswordWrapAndWrongPasswordFails() {
        val vaultKey = VaultCrypto.randomBytes(32)
        val salt = VaultCrypto.randomBytes(32)
        val kek = VaultCrypto.deriveKey("Master-Uji-123!".toCharArray(), salt, 10_000)
        val wrapped = VaultCrypto.wrapKey(kek, vaultKey, "master")
        assertArrayEquals(vaultKey, VaultCrypto.unwrapKey(kek, wrapped, "master"))
        val wrong = VaultCrypto.deriveKey("Master-Salah-123!".toCharArray(), salt, 10_000)
        assertThrows(Exception::class.java) { VaultCrypto.unwrapKey(wrong, wrapped, "master") }
    }

    @Test
    fun recoveryKeyWrapAndFormat() {
        val vaultKey = VaultCrypto.randomBytes(32)
        val recovery = VaultCrypto.randomBytes(32)
        val wrapped = VaultCrypto.wrapKey(recovery, vaultKey, "recovery")
        assertArrayEquals(vaultKey, VaultCrypto.unwrapKey(recovery, wrapped, "recovery"))
        assertArrayEquals(recovery, VaultCrypto.parseRecoveryKey(VaultCrypto.formatRecoveryKey(recovery)))
    }

    @Test
    fun tamperedCiphertextFails() {
        val key = VaultCrypto.randomBytes(32)
        val encrypted = VaultCrypto.encrypt(key, "isi vault uji".toByteArray())
        val tampered = encrypted.ciphertext.copyOf()
        tampered[0] = (tampered[0].toInt() xor 1).toByte()
        assertThrows(Exception::class.java) {
            VaultCrypto.decrypt(key, encrypted.iv, tampered)
        }
    }

    @Test
    fun pinWrapRoundTripAndWrongPinFails() {
        val vaultKey = VaultCrypto.randomBytes(32)
        val salt = VaultCrypto.randomBytes(32)
        val wrapped = VaultCrypto.pinWrapKey("482916".toCharArray(), salt, 10_000, vaultKey)
        assertArrayEquals(
            vaultKey,
            VaultCrypto.pinUnwrapKey("482916".toCharArray(), salt, 10_000, wrapped)
        )
        assertThrows(Exception::class.java) {
            VaultCrypto.pinUnwrapKey("482917".toCharArray(), salt, 10_000, wrapped)
        }
    }

    @Test
    fun generatedPasswordLength() {
        assertEquals(20, VaultCrypto.generatePassword(20).length)
    }
}

package id.brankasakun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/** Tes kebijakan penjaga: batas baca, PIN lemah, parameter PIN, updater, Drive. */
class GuardPolicyTest {

    /** Token sesi lama tidak berlaku sesudah invalidasi. */
    @Test
    fun tokenSesiLamaGugurSesudahKunci() {
        val session = SessionGeneration()
        val token = session.current()
        assertTrue(session.isCurrent(token))
        session.invalidate()
        assertFalse(session.isCurrent(token))
        assertTrue(session.isCurrent(session.current()))
    }

    /** Baca berbatas menerima di bawah batas dan menolak di atasnya. */
    @Test
    fun bacaBerbatasMenolakKelebihan() {
        val data = ByteArray(100) { 1 }
        assertEquals(100, readBytesCapped(ByteArrayInputStream(data), 100, "Uji").size)
        val error = assertThrows(IllegalArgumentException::class.java) {
            readBytesCapped(ByteArrayInputStream(data), 50, "File backup")
        }
        assertTrue(error.message!!.contains("terlalu besar"))
    }

    /** PIN daftar hitam, urutan, sama semua, dan pola berulang ditolak. */
    @Test
    fun pinLemahDitolak() {
        for (pin in listOf(
            "123456", "654321", "111111", "000000", "012345", "234567",
            "987654", "121212", "123123", "112233", "777777"
        )) {
            assertTrue(pin, isWeakPin(pin))
        }
        assertFalse(isWeakPin("482916"))
        assertFalse(isWeakPin("739201"))
    }

    /** Parameter PIN di luar rentang wajar ditolak, yang sah diterima. */
    @Test
    fun parameterPinDivalidasi() {
        assertTrue(pinParamsValid(2, 120_000, 32, 12, 12, 64, 0))
        assertTrue(pinParamsValid(1, 120_000, 32, 0, 12, 48, 32))
        assertFalse(pinParamsValid(2, 1_000, 32, 12, 12, 64, 0))
        assertFalse(pinParamsValid(2, 5_000_000, 32, 12, 12, 64, 0))
        assertFalse(pinParamsValid(2, 120_000, 4, 12, 12, 64, 0))
        assertFalse(pinParamsValid(2, 120_000, 32, 8, 12, 64, 0))
        assertFalse(pinParamsValid(2, 120_000, 32, 12, 12, 32, 0))
        assertFalse(pinParamsValid(1, 120_000, 32, 0, 12, 48, 16))
    }

    /** URL update hanya HTTPS host GitHub yang dikenal. */
    @Test
    fun urlUpdateDibatasi() {
        assertTrue(
            isAllowedUpdateUrl(
                "https://github.com/bg-dw/brankas-akun-releases/releases/download/v1/app.apk"
            )
        )
        assertTrue(isAllowedUpdateUrl("https://objects.githubusercontent.com/x/app.apk"))
        assertTrue(isAllowedUpdateUrl("https://raw.githubusercontent.com/x/app.apk"))
        assertFalse(isAllowedUpdateUrl("http://github.com/x/app.apk"))
        assertFalse(isAllowedUpdateUrl("https://example.com/app.apk"))
        assertFalse(isAllowedUpdateUrl("https://github.com.evil.com/app.apk"))
        assertFalse(isAllowedUpdateUrl("https://user@github.com/app.apk"))
        assertFalse(isAllowedUpdateUrl("bukan url"))
    }

    /** Arsip APK hanya diterima bila paket, versi, sertifikat cocok. */
    @Test
    fun arsipUpdateDiverifikasi() {
        val certs = setOf("abc")
        assertTrue(
            isUpdateArchiveAcceptable(
                "id.brankasakun", 16, certs, "id.brankasakun", 15, certs, 16
            )
        )
        assertFalse(
            isUpdateArchiveAcceptable(
                "id.lain", 16, certs, "id.brankasakun", 15, certs, 16
            )
        )
        assertFalse(
            isUpdateArchiveAcceptable(
                "id.brankasakun", 15, certs, "id.brankasakun", 15, certs, 0
            )
        )
        assertFalse(
            isUpdateArchiveAcceptable(
                "id.brankasakun", 17, certs, "id.brankasakun", 15, certs, 16
            )
        )
        assertFalse(
            isUpdateArchiveAcceptable(
                "id.brankasakun", 16, setOf("xyz"), "id.brankasakun", 15, certs, 16
            )
        )
        assertFalse(
            isUpdateArchiveAcceptable(
                "id.brankasakun", 16, emptySet(), "id.brankasakun", 15, certs, 16
            )
        )
    }

    /** Waktu Drive terbaca dengan/tanpa milidetik dan dengan offset. */
    @Test
    fun waktuDriveToleran() {
        val withMillis = parseDriveModifiedTime("2026-12-27T04:10:51.123Z")
        val withoutMillis = parseDriveModifiedTime("2026-12-27T04:10:51Z")
        assertEquals(123L, withMillis - withoutMillis)
        assertEquals(
            withoutMillis,
            parseDriveModifiedTime("2026-12-27T11:10:51+07:00")
        )
        assertEquals(
            withMillis,
            parseDriveModifiedTime("2026-12-27T04:10:51.123456Z")
        )
        assertEquals(0L, parseDriveModifiedTime(""))
        assertEquals(0L, parseDriveModifiedTime("bukan waktu"))
    }
}

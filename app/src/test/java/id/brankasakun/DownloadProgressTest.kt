package id.brankasakun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressTest {

    @Test
    fun persenTerhitungDanTerbatas() {
        assertEquals(0, DownloadProgress(0, 4_100_000, 0).percent)
        assertEquals(50, DownloadProgress(2_050_000, 4_100_000, 0).percent)
        assertEquals(100, DownloadProgress(4_100_000, 4_100_000, 0).percent)
        // Server melaporkan total lebih kecil dari yang datang: tetap 100.
        assertEquals(100, DownloadProgress(5_000_000, 4_100_000, 0).percent)
    }

    @Test
    fun persenNullBilaTotalTidakDiketahui() {
        assertNull(DownloadProgress(1_000_000, 0, 0).percent)
        assertNull(DownloadProgress(1_000_000, -1, 0).percent)
    }

    @Test
    fun formatUkuranKomaDesimal() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1,0 KB", formatBytes(1024))
        assertEquals("350 KB", formatBytes(350 * 1024))
        assertEquals("2,1 MB", formatBytes((2.1 * 1024 * 1024).toLong()))
        assertEquals("4,1 MB", formatBytes((4.1 * 1024 * 1024).toLong()))
        assertEquals("0 B", formatBytes(-5))
    }

    @Test
    fun formatKecepatanDanBarisProgress() {
        assertEquals("0 KB/dtk", formatSpeed(0))
        assertEquals("350 KB/dtk", formatSpeed(350 * 1024))
        assertEquals("1,2 MB/dtk", formatSpeed((1.2 * 1024 * 1024).toLong()))
        assertEquals(
            "50% • 2,0 MB dari 4,0 MB • 350 KB/dtk",
            formatDownloadProgress(
                DownloadProgress(2 * 1024 * 1024, 4 * 1024 * 1024, 350 * 1024)
            )
        )
        // Total tidak diketahui: tanpa persen dan tanpa "dari".
        assertEquals(
            "2,0 MB • 350 KB/dtk",
            formatDownloadProgress(DownloadProgress(2 * 1024 * 1024, 0, 350 * 1024))
        )
    }

    @Test
    fun kecepatanDihaluskanTidakMelompatLiar() {
        val meter = DownloadSpeedMeter()
        assertEquals(0, meter.sample(0, 0))
        // 100 KB dalam 1 detik.
        assertEquals(100 * 1024, meter.sample(100 * 1024, 1000))
        // Lonjakan sesaat 1 MB/dtk tidak langsung jadi angka tampil:
        // hasil halus bergerak sebagian ke arah lonjakan saja.
        val sesudahLonjakan = meter.sample(100 * 1024 + 1024 * 1024, 2000)
        assertTrue(sesudahLonjakan > 100 * 1024)
        assertTrue(sesudahLonjakan < 1024 * 1024)
        // Sampel terlalu rapat tidak mengubah angka.
        assertEquals(sesudahLonjakan, meter.sample(100 * 1024 + 1024 * 1024, 2050))
    }

    @Test
    fun kecepatanMulaiUlangBilaUnduhanMengulang() {
        val meter = DownloadSpeedMeter()
        meter.sample(500 * 1024, 0)
        assertTrue(meter.sample(600 * 1024, 1000) > 0)
        assertEquals(0, meter.sample(0, 2000))
    }
}

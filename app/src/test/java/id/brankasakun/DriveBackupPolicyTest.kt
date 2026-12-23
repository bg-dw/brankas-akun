package id.brankasakun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tes kebijakan backup Google Drive: hanya satu berkas terakhir yang
 * dipertahankan, duplikat dibersihkan, dan status tampil jujur untuk
 * keadaan belum aktif/menunggu/sukses.
 */
class DriveBackupPolicyTest {

    /** Belum ada berkas di Drive berarti buat baru, tidak ada yang dihapus. */
    @Test
    fun belumAdaBerkas() {
        val (keep, extras) = DriveBackupPolicy.planSingleFile(emptyList())
        assertNull(keep)
        assertTrue(extras.isEmpty())
    }

    /** Satu berkas dipertahankan dan ditimpa isinya, tanpa penghapusan. */
    @Test
    fun satuBerkasDipertahankan() {
        val (keep, extras) = DriveBackupPolicy.planSingleFile(listOf("a" to 100L))
        assertEquals("a", keep)
        assertTrue(extras.isEmpty())
    }

    /** Duplikat lama dihapus; yang paling baru diubah yang dipertahankan. */
    @Test
    fun duplikatDibersihkanSisakanTerbaru() {
        val (keep, extras) = DriveBackupPolicy.planSingleFile(
            listOf("lama" to 100L, "terbaru" to 300L, "tengah" to 200L)
        )
        assertEquals("terbaru", keep)
        assertEquals(listOf("tengah", "lama"), extras)
    }

    /** Status belum aktif, menunggu, dan sukses terbaca jujur. */
    @Test
    fun statusJujur() {
        assertTrue(DriveBackupPolicy.statusText(false, 0L, null).contains("belum diaktifkan"))
        assertTrue(
            DriveBackupPolicy.statusText(true, 0L, "tidak ada jaringan/login")
                .contains("menunggu jaringan/login")
        )
        assertTrue(
            DriveBackupPolicy.statusText(true, 1_700_000_000_000L, null)
                .contains("backup terakhir")
        )
        assertTrue(
            DriveBackupPolicy.statusText(true, 1_700_000_000_000L, "izin Drive belum diberikan")
                .contains("backup terakhir")
        )
    }
}

package id.brankasakun

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tes kebijakan penjadwalan backup: job periodik tidak boleh dijadwal
 * ulang (mereset timer 24 jam), dan backup yang belum pernah/terlambat
 * selesai harus dianggap basi agar dijalankan susulan.
 */
class BackupSchedulePolicyTest {
    private val now = 1_700_000_000_000L
    private val period = BackupSchedulePolicy.PERIOD_MS

    /** Belum pernah backup sukses berarti basi, perlu susulan. */
    @Test
    fun belumPernahSuksesDianggapBasi() {
        assertTrue(BackupSchedulePolicy.isStale(0L, now))
    }

    /** Backup sukses belum lewat 24 jam tidak basi. */
    @Test
    fun suksesBaruTidakBasi() {
        assertFalse(BackupSchedulePolicy.isStale(now - period + 1, now))
        assertFalse(BackupSchedulePolicy.isStale(now, now))
    }

    /** Backup sukses tepat/lewat 24 jam dianggap basi. */
    @Test
    fun suksesLewatSehariDianggapBasi() {
        assertTrue(BackupSchedulePolicy.isStale(now - period, now))
        assertTrue(BackupSchedulePolicy.isStale(now - period * 3, now))
    }

    /** Job yang sudah menunggu tidak dijadwal ulang agar timer tidak reset. */
    @Test
    fun jobMenungguTidakDijadwalUlang() {
        assertFalse(BackupSchedulePolicy.shouldSchedulePeriodic(alreadyPending = true))
        assertTrue(BackupSchedulePolicy.shouldSchedulePeriodic(alreadyPending = false))
    }
}

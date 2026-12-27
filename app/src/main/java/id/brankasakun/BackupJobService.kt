package id.brankasakun

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kebijakan murni penjadwalan backup harian, terpisah dari Android supaya
 * bisa diuji unit.
 *
 * Penyebab lama backup tidak pernah jalan: schedule() dipanggil setiap
 * unlock dan JobScheduler.schedule() dengan id yang sama mengganti job
 * sekaligus mereset timer periodik 24 jam, jadi selama aplikasi dibuka
 * tiap hari job tidak pernah sampai waktunya. Karena itu job periodik
 * hanya dijadwalkan bila belum ada yang menunggu, dan backup yang belum
 * pernah/terlambat selesai dijalankan susulan saat itu juga.
 */
object BackupSchedulePolicy {
    /** Periode backup terjadwal: 24 jam. */
    const val PERIOD_MS = 24 * 60 * 60 * 1000L

    /**
     * Apakah backup terakhir sudah basi sehingga perlu susulan sekarang.
     *
     * @param lastSuccessMs waktu backup sukses terakhir, 0 bila belum pernah.
     * @param nowMs waktu sekarang.
     * @return true bila belum pernah sukses atau sudah lewat satu periode.
     */
    fun isStale(lastSuccessMs: Long, nowMs: Long): Boolean =
        lastSuccessMs <= 0L || nowMs - lastSuccessMs >= PERIOD_MS

    /**
     * Apakah job periodik perlu dijadwalkan; menjadwal ulang job yang sudah
     * menunggu akan mereset timernya dan backup tidak pernah jalan.
     *
     * @param alreadyPending true bila job periodik sudah terdaftar.
     * @return true hanya bila belum ada job yang menunggu.
     */
    fun shouldSchedulePeriodic(alreadyPending: Boolean): Boolean = !alreadyPending
}

/** Layanan job backup harian terenkripsi lokal. */
class BackupJobService : JobService() {
    /**
     * Jalankan backup di thread latar, lalu laporkan job selesai.
     *
     * @param params parameter job dari sistem.
     * @return true karena pekerjaan berjalan asinkron.
     */
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            performBackup(applicationContext, notify = true)
            jobFinished(params, false)
        }.start()
        return true
    }

    /**
     * Minta penjadwalan ulang bila sistem menghentikan job di tengah jalan.
     *
     * @param params parameter job dari sistem.
     * @return true agar job dicoba lagi nanti.
     */
    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        const val PREFS = "backup_status"
        const val KEY_LAST_SUCCESS = "last_success"
        const val KEY_LAST_ERROR = "last_error"
        private const val CHANNEL_ID = "backup"
        private const val JOB_ID = 4201

        /** Penanda backup susulan sedang berjalan, mencegah jalan ganda. */
        @Volatile
        private var catchUpRunning = false

        /**
         * Kunci global satu backup: job harian, backup susulan, dan
         * pemicu manual tidak pernah menulis berkas backup bersamaan.
         */
        private val backupRunning = AtomicBoolean(false)

        /**
         * Pastikan backup harian terdaftar tanpa mereset timernya, dan
         * jalankan backup susulan sekarang juga bila belum pernah selesai
         * atau sudah lewat 24 jam. Aman dipanggil setiap unlock.
         *
         * @param context konteks aplikasi/activity pemanggil.
         */
        fun schedule(context: Context) {
            val appContext = context.applicationContext
            val scheduler = appContext.getSystemService(JobScheduler::class.java)
            if (BackupSchedulePolicy.shouldSchedulePeriodic(
                    scheduler.getPendingJob(JOB_ID) != null
                )
            ) {
                val job = JobInfo.Builder(
                    JOB_ID, ComponentName(appContext, BackupJobService::class.java)
                )
                    .setPeriodic(BackupSchedulePolicy.PERIOD_MS, 60 * 60 * 1000L)
                    .setPersisted(true)
                    .setRequiresBatteryNotLow(true)
                    .build()
                scheduler.schedule(job)
            }
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (BackupSchedulePolicy.isStale(
                    prefs.getLong(KEY_LAST_SUCCESS, 0L), System.currentTimeMillis()
                ) && VaultStore(appContext).exists()
            ) {
                synchronized(this) {
                    if (catchUpRunning) return
                    catchUpRunning = true
                }
                Thread {
                    try {
                        performBackup(appContext, notify = false)
                    } finally {
                        catchUpRunning = false
                    }
                }.start()
            }
        }

        /**
         * Salin vault terenkripsi menjadi berkas backup terjadwal secara
         * atomik, catat hasil sukses/gagalnya. Format dan enkripsi backup
         * tidak diubah: isinya byte vault yang sama persis.
         *
         * @param context konteks aplikasi.
         * @param notify true menampilkan notifikasi hasil (jalur job harian).
         * @return true bila backup selesai tersimpan.
         */
        fun performBackup(context: Context, notify: Boolean): Boolean {
            if (!backupRunning.compareAndSet(false, true)) return false
            try {
                return performBackupLocked(context, notify)
            } finally {
                backupRunning.set(false)
            }
        }

        /**
         * Isi [performBackup] yang hanya jalan satu per satu berkat
         * kunci global di pemanggilnya.
         *
         * @param context konteks aplikasi.
         * @param notify true menampilkan notifikasi hasil (jalur job harian).
         * @return true bila backup selesai tersimpan.
         */
        private fun performBackupLocked(context: Context, notify: Boolean): Boolean {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return try {
                val store = VaultStore(context)
                if (!store.exists()) throw IllegalStateException("Brankas belum dibuat")
                val bytes = readValidVaultBytes(store)
                store.scheduledBackupFile.parentFile?.mkdirs()
                // Nama sementara unik + fsync sebelum rename; rename yang
                // gagal tidak menimpa backup lama secara langsung, backup
                // lama tetap utuh dan kegagalan dilaporkan.
                val tmp = File(
                    store.backupDir, "backup-terbaru." + UUID.randomUUID() + ".tmp"
                )
                try {
                    java.io.FileOutputStream(tmp).use { out ->
                        out.write(bytes)
                        out.flush()
                        out.fd.sync()
                    }
                    if (!tmp.renameTo(store.scheduledBackupFile)) {
                        throw java.io.IOException("Backup tidak dapat disimpan")
                    }
                } finally {
                    tmp.delete()
                }
                VaultStore.syncDirectory(store.backupDir)
                // Validasi hasil tulis: baca ulang dan pastikan isinya
                // persis vault sah yang baru ditulis.
                val written = store.scheduledBackupFile.inputStream().use {
                    readBytesCapped(it, VaultStore.MAX_VAULT_BYTES, "Berkas backup")
                }
                VaultFile.fromJson(org.json.JSONObject(written.toString(Charsets.UTF_8)))
                if (!written.contentEquals(bytes)) {
                    throw java.io.IOException("Backup tersimpan tidak utuh")
                }
                val now = System.currentTimeMillis()
                prefs.edit().putLong(KEY_LAST_SUCCESS, now).remove(KEY_LAST_ERROR).apply()
                // Backup Drive menyusul sesudah lokal selesai; kegagalannya
                // (offline/belum login/izin ditolak) dicatat sebagai status
                // Drive dan tidak menggagalkan backup lokal.
                if (DriveBackup.isEnabled(context)) {
                    runCatching { DriveBackup.uploadLatest(context, bytes) }
                }
                if (notify) {
                    notifyBackup(
                        context,
                        "Backup terenkripsi tersimpan di aplikasi. Buka Brankas Akun untuk membagikannya ke Google Drive/Gmail."
                    )
                }
                true
            } catch (e: Exception) {
                prefs.edit().putString(KEY_LAST_ERROR, e.message ?: "Backup gagal").apply()
                if (notify) {
                    notifyBackup(
                        context,
                        "Backup terenkripsi gagal dibuat. Buka aplikasi untuk melihat statusnya."
                    )
                }
                false
            }
        }

        /**
         * Baca byte vault dan pastikan isinya vault terenkripsi yang sah;
         * dicoba sekali lagi sesudah jeda singkat bila kebetulan terbaca
         * saat vault sedang ditulis ulang.
         *
         * @param store penyimpanan vault.
         * @return byte vault yang sah.
         */
        private fun readValidVaultBytes(store: VaultStore): ByteArray {
            var lastError: Exception? = null
            repeat(2) { attempt ->
                try {
                    val bytes = store.readVaultBytes()
                    VaultFile.fromJson(org.json.JSONObject(bytes.toString(Charsets.UTF_8)))
                    return bytes
                } catch (e: Exception) {
                    lastError = e
                    if (attempt == 0) Thread.sleep(500)
                }
            }
            throw lastError ?: IllegalStateException("Brankas tidak dapat dibaca")
        }

        /**
         * Teks status backup terjadwal untuk layar Backup. Waktu sukses
         * diambil dari catatan terakhir atau waktu berkas backupnya,
         * mana yang lebih baru, supaya peringatan "belum ada yang selesai"
         * hanya tampil bila memang belum ada backup yang selesai.
         *
         * @param context konteks aplikasi/activity pemanggil.
         * @return teks status siap tampil.
         */
        fun statusText(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val file = VaultStore(context.applicationContext).scheduledBackupFile
            val fileTime = if (file.exists()) file.lastModified() else 0L
            val last = maxOf(prefs.getLong(KEY_LAST_SUCCESS, 0L), fileTime)
            val error = prefs.getString(KEY_LAST_ERROR, null)
            val format = SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
            val local = when {
                error != null && last == 0L -> "Backup terjadwal terakhir gagal: $error"
                error != null -> "Backup sukses terakhir ${format.format(Date(last))}. Percobaan berikutnya gagal: $error"
                last > 0 -> "Backup terenkripsi lokal terakhir: ${format.format(Date(last))}."
                else -> "Backup terjadwal aktif harian; belum ada backup terjadwal yang selesai."
            }
            return local + "\n" + DriveBackup.statusText(context)
        }

        /**
         * Tampilkan notifikasi hasil backup harian.
         *
         * @param context konteks aplikasi.
         * @param message isi notifikasi.
         */
        private fun notifyBackup(context: Context, message: String) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID, "Backup Brankas Akun", NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            val intent = Intent(context, MainActivity::class.java)
            val pending = PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = android.app.Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("Brankas Akun")
                .setContentText(message)
                .setStyle(android.app.Notification.BigTextStyle().bigText(message))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            runCatching { manager.notify(1001, notification) }
        }
    }
}

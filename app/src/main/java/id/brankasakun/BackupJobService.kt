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

class BackupJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            try {
                val store = VaultStore(applicationContext)
                if (!store.exists()) throw IllegalStateException("Vault belum dibuat")
                val bytes = store.readVaultBytes()
                // Parse to ensure only a valid encrypted vault is copied.
                VaultFile.fromJson(org.json.JSONObject(bytes.toString(Charsets.UTF_8)))
                store.scheduledBackupFile.parentFile?.mkdirs()
                val tmp = File(store.backupDir, "backup-terbaru.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(store.scheduledBackupFile)) {
                    store.scheduledBackupFile.writeBytes(bytes); tmp.delete()
                }
                val now = System.currentTimeMillis()
                prefs.edit().putLong(KEY_LAST_SUCCESS, now).remove(KEY_LAST_ERROR).apply()
                notifyBackup("Backup terenkripsi tersimpan di aplikasi. Buka Brankas Akun untuk membagikannya ke Google Drive/Gmail.")
            } catch (e: Exception) {
                prefs.edit().putString(KEY_LAST_ERROR, e.message ?: "Backup gagal").apply()
                notifyBackup("Backup terenkripsi gagal dibuat. Buka aplikasi untuk melihat statusnya.")
            } finally {
                jobFinished(params, false)
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    private fun notifyBackup(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Backup Brankas Akun", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val intent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = android.app.Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Brankas Akun")
            .setContentText(message)
            .setStyle(android.app.Notification.BigTextStyle().bigText(message))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(1001, notification) }
    }

    companion object {
        const val PREFS = "backup_status"
        const val KEY_LAST_SUCCESS = "last_success"
        const val KEY_LAST_ERROR = "last_error"
        private const val CHANNEL_ID = "backup"
        private const val JOB_ID = 4201

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, BackupJobService::class.java))
                .setPeriodic(24 * 60 * 60 * 1000L, 60 * 60 * 1000L)
                .setPersisted(true)
                .setRequiresBatteryNotLow(true)
                .build()
            scheduler.schedule(job)
        }

        fun statusText(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val last = prefs.getLong(KEY_LAST_SUCCESS, 0L)
            val error = prefs.getString(KEY_LAST_ERROR, null)
            val format = SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
            return when {
                error != null && last == 0L -> "Backup terjadwal terakhir gagal: $error"
                error != null -> "Backup sukses terakhir ${format.format(Date(last))}. Percobaan berikutnya gagal: $error"
                last > 0 -> "Backup terenkripsi lokal terakhir: ${format.format(Date(last))}"
                else -> "Backup terjadwal aktif harian; belum ada backup terjadwal yang selesai."
            }
        }
    }
}

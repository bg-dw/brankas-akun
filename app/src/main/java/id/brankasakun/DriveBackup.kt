package id.brankasakun

import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Kebijakan murni backup Google Drive, terpisah dari Android/jaringan
 * supaya bisa diuji unit: di Drive selalu hanya satu berkas backup
 * terakhir, duplikat lama dibersihkan.
 */
object DriveBackupPolicy {
    /** Nama berkas backup tunggal di appDataFolder Drive. */
    const val FILE_NAME = "brankas-akun-backup.brankasbackup"

    /**
     * Pilih berkas yang dipertahankan (paling baru diubah) dan sisanya
     * yang harus dihapus supaya hanya satu backup terakhir yang ada.
     *
     * @param files daftar berkas backup di Drive (id + waktu ubah epoch ms).
     * @return pasangan id berkas yang dipertahankan (null bila belum ada)
     *   dan daftar id duplikat yang dihapus.
     */
    fun planSingleFile(files: List<Pair<String, Long>>): Pair<String?, List<String>> {
        if (files.isEmpty()) return null to emptyList()
        val sorted = files.sortedByDescending { it.second }
        return sorted.first().first to sorted.drop(1).map { it.first }
    }

    /**
     * Teks status backup Drive untuk layar Backup.
     *
     * @param enabled true bila pengguna sudah mengaktifkan backup Drive.
     * @param lastSuccessMs waktu unggah Drive sukses terakhir, 0 bila belum.
     * @param lastError pesan kegagalan terakhir, null bila tidak ada.
     * @return teks status siap tampil.
     */
    fun statusText(enabled: Boolean, lastSuccessMs: Long, lastError: String?): String {
        if (!enabled) return "Drive: belum diaktifkan."
        val format = SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
        return when {
            lastError != null && lastSuccessMs > 0 ->
                "Drive: backup terakhir ${format.format(Date(lastSuccessMs))}; percobaan berikutnya menunggu ($lastError)."
            lastError != null ->
                "Drive: menunggu jaringan/login ($lastError); dicoba lagi pada backup berikutnya."
            lastSuccessMs > 0 ->
                "Drive: backup terakhir ${format.format(Date(lastSuccessMs))} (satu berkas terakhir)."
            else -> "Drive: aktif; menunggu backup berikutnya."
        }
    }
}

/** Izin Drive belum diberikan pengguna; perlu persetujuan interaktif. */
class DriveConsentNeededException : Exception("Izin Google Drive belum diberikan")

/**
 * Backup terenkripsi ke Google Drive akun yang sedang login, di ruang
 * aplikasi tersembunyi (appDataFolder) dengan scope drive.appdata:
 * aplikasi hanya bisa melihat berkas buatannya sendiri, tidak menyentuh
 * berkas Drive lain milik pengguna. Isi yang diunggah byte backup
 * terenkripsi yang sama persis dengan backup lokal, tidak pernah
 * plaintext. Di Drive selalu hanya satu berkas terakhir: unggahan
 * menimpa isi berkas yang ada dan duplikat dibersihkan.
 */
object DriveBackup {
    const val KEY_ENABLED = "drive_enabled"
    const val KEY_LAST_SUCCESS = "drive_last_success"
    const val KEY_LAST_ERROR = "drive_last_error"
    private const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    private const val FILES_URL = "https://www.googleapis.com/drive/v3/files"
    private const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
    private const val AUTH_TIMEOUT_SECONDS = 30L
    private const val MAX_BACKUP_BYTES = 5L * 1024 * 1024
    private const val MAX_RESPONSE_BYTES = 1024L * 1024
    private const val MAX_ERROR_BYTES = 64L * 1024

    /**
     * Apakah backup Drive sudah diaktifkan pengguna.
     *
     * @param context konteks aplikasi/activity pemanggil.
     * @return true bila sudah diaktifkan.
     */
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(BackupJobService.PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    /**
     * Tandai backup Drive aktif sesudah pengguna memberi izin.
     *
     * @param context konteks aplikasi/activity pemanggil.
     */
    fun setEnabled(context: Context) {
        context.getSharedPreferences(BackupJobService.PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, true).apply()
    }

    /**
     * Teks status Drive dari catatan terakhir.
     *
     * @param context konteks aplikasi/activity pemanggil.
     * @return teks status siap tampil.
     */
    fun statusText(context: Context): String {
        val prefs = context.getSharedPreferences(BackupJobService.PREFS, Context.MODE_PRIVATE)
        return DriveBackupPolicy.statusText(
            prefs.getBoolean(KEY_ENABLED, false),
            prefs.getLong(KEY_LAST_SUCCESS, 0L),
            prefs.getString(KEY_LAST_ERROR, null)
        )
    }

    /**
     * Minta otorisasi Drive. Bila izin belum pernah diberikan, hasil
     * membawa resolusi persetujuan yang harus dijalankan activity;
     * sesudah izin diberikan, panggilan berikutnya diam (tanpa UI)
     * sehingga backup terjadwal bisa mengunggah sendiri.
     *
     * @param context konteks aplikasi/activity pemanggil.
     * @return hasil otorisasi (token akses atau resolusi persetujuan).
     */
    fun authorize(context: Context): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
            .build()
        return Tasks.await(
            Identity.getAuthorizationClient(context).authorize(request),
            AUTH_TIMEOUT_SECONDS, TimeUnit.SECONDS
        )
    }

    /**
     * Ambil token akses Drive tanpa UI; melempar
     * [DriveConsentNeededException] bila izin belum diberikan.
     *
     * @param context konteks aplikasi.
     * @return token akses OAuth untuk Drive API.
     */
    private fun accessToken(context: Context): String {
        val result = authorize(context)
        if (result.hasResolution()) throw DriveConsentNeededException()
        return result.accessToken ?: throw IOException("Token Drive kosong")
    }

    /**
     * Unggah backup terenkripsi sebagai satu-satunya berkas backup di
     * appDataFolder: timpa isi berkas yang ada, buat baru bila belum ada,
     * lalu hapus duplikat supaya tidak menumpuk. Hasil dicatat untuk
     * status; kegagalan dilempar ke pemanggil dan tidak menggagalkan
     * backup lokal.
     *
     * @param context konteks aplikasi.
     * @param bytes byte backup terenkripsi.
     */
    fun uploadLatest(context: Context, bytes: ByteArray) {
        val prefs = context.getSharedPreferences(BackupJobService.PREFS, Context.MODE_PRIVATE)
        try {
            val token = accessToken(context)
            val (keepId, extraIds) = DriveBackupPolicy.planSingleFile(listBackupFiles(token))
            if (keepId != null) {
                request(
                    "$UPLOAD_URL/$keepId?uploadType=media", "PATCH", token,
                    bytes, "application/octet-stream"
                )
            } else {
                createFile(token, bytes)
            }
            extraIds.forEach { id ->
                runCatching { request("$FILES_URL/$id", "DELETE", token, null, null) }
            }
            prefs.edit()
                .putLong(KEY_LAST_SUCCESS, System.currentTimeMillis())
                .remove(KEY_LAST_ERROR)
                .apply()
        } catch (e: Exception) {
            prefs.edit()
                .putString(KEY_LAST_ERROR, friendlyError(e))
                .apply()
            throw e
        }
    }

    /**
     * Unduh berkas backup terakhir dari appDataFolder Drive.
     *
     * @param context konteks aplikasi.
     * @return byte backup terenkripsi.
     */
    fun downloadLatest(context: Context): ByteArray {
        val token = accessToken(context)
        val (keepId, _) = DriveBackupPolicy.planSingleFile(listBackupFiles(token))
        val id = keepId ?: throw IOException("Belum ada backup di Google Drive")
        return requestBytes("$FILES_URL/$id?alt=media", token, maxBytes = MAX_BACKUP_BYTES)
    }

    /**
     * Daftar berkas backup aplikasi ini di appDataFolder.
     *
     * @param token token akses Drive.
     * @return daftar pasangan id berkas dan waktu ubah epoch ms.
     */
    private fun listBackupFiles(token: String): List<Pair<String, Long>> {
        val query = URLEncoder.encode(
            "name = '${DriveBackupPolicy.FILE_NAME}' and trashed = false", "UTF-8"
        )
        val body = request(
            "$FILES_URL?spaces=appDataFolder&pageSize=100&q=$query&fields=files(id,modifiedTime)",
            "GET", token, null, null
        )
        val files = JSONObject(body).optJSONArray("files") ?: return emptyList()
        return (0 until files.length()).map { i ->
            val file = files.getJSONObject(i)
            file.getString("id") to parseDriveModifiedTime(file.optString("modifiedTime"))
        }
    }

    /**
     * Buat berkas backup baru di appDataFolder (multipart metadata + isi).
     *
     * @param token token akses Drive.
     * @param bytes byte backup terenkripsi.
     */
    private fun createFile(token: String, bytes: ByteArray) {
        val boundary = "brankas-${System.currentTimeMillis()}"
        val metadata = JSONObject()
            .put("name", DriveBackupPolicy.FILE_NAME)
            .put("parents", org.json.JSONArray().put("appDataFolder"))
            .toString()
        val body = buildString {
            append("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadata)
            append("\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n")
        }.toByteArray(Charsets.UTF_8) + bytes +
            "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        request(
            "$UPLOAD_URL?uploadType=multipart", "POST", token, body,
            "multipart/related; boundary=$boundary"
        )
    }

    /**
     * Permintaan HTTP ke Drive API yang mengembalikan teks respons;
     * status bukan 2xx dilempar sebagai IOException berisi ringkasan.
     *
     * @param url alamat permintaan.
     * @param method metode HTTP.
     * @param token token akses Drive.
     * @param body isi permintaan, null bila tidak ada.
     * @param contentType tipe isi, null bila tidak ada.
     * @return teks respons.
     */
    private fun request(
        url: String, method: String, token: String,
        body: ByteArray?, contentType: String?
    ): String = requestBytes(url, token, method, body, contentType)
        .toString(Charsets.UTF_8)

    /**
     * Permintaan HTTP ke Drive API yang mengembalikan byte respons.
     *
     * @param url alamat permintaan.
     * @param token token akses Drive.
     * @param method metode HTTP.
     * @param body isi permintaan, null bila tidak ada.
     * @param contentType tipe isi, null bila tidak ada.
     * @param maxBytes batas byte respons sukses.
     * @return byte respons.
     */
    private fun requestBytes(
        url: String, token: String, method: String = "GET",
        body: ByteArray? = null, contentType: String? = null,
        maxBytes: Long = MAX_RESPONSE_BYTES
    ): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            if (body != null) {
                connection.doOutput = true
                if (contentType != null) {
                    connection.setRequestProperty("Content-Type", contentType)
                }
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream
            else connection.errorStream
            // Respons dibaca streaming berbatas: backup Drive maks 5 MB,
            // respons API lain maks 1 MB, bukan readBytes tanpa batas.
            val response = stream?.use {
                readBytesCapped(
                    it,
                    if (code in 200..299) maxBytes else MAX_ERROR_BYTES,
                    "Respons Google Drive"
                )
            } ?: ByteArray(0)
            if (code !in 200..299) {
                throw IOException("Drive HTTP $code: ${response.toString(Charsets.UTF_8).take(200)}")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Ringkas kegagalan Drive menjadi pesan status yang jujur dan pendek.
     *
     * @param e kegagalan yang terjadi.
     * @return pesan ringkas untuk status.
     */
    private fun friendlyError(e: Exception): String = when {
        e is DriveConsentNeededException -> "izin Drive belum diberikan"
        e.message?.contains("accessNotConfigured") == true ->
            "izin Drive belum siap"
        e is IOException && e.message?.startsWith("Drive HTTP") == true ->
            "Drive belum bisa diakses"
        else -> "tidak ada jaringan/login"
    }
}

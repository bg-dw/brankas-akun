package id.brankasakun

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Konfigurasi sumber update Brankas Akun, pola yang sama dengan Padu.
 * Rilis diterbitkan di repo publik [RELEASES_REPO] dengan konvensi:
 * tag vX.Y.Z, baris pertama catatan rilis `versionCode: N`, aset APK,
 * dan bila ada baris `sha256: <hex>` unduhan diverifikasi terhadapnya.
 * Cadangan bila API GitHub tidak terjangkau/kena rate limit adalah
 * berkas update.json di repo yang sama dengan field versionCode,
 * versionName, apkUrl, dan sha256 (opsional).
 *
 * CATATAN: repo rilis ini belum dibuat; updater baru berfungsi sesudah
 * repo + rilis pertama diterbitkan.
 */
object UpdateConfig {
    const val RELEASES_REPO = "bg-dw/brankas-akun-releases"
    const val UPDATE_JSON_URL =
        "https://raw.githubusercontent.com/$RELEASES_REPO/main/update.json"
}

/**
 * Satu rilis yang lebih baru dari versi terpasang.
 *
 * @param versionCode versionCode rilis.
 * @param versionName nama versi rilis, mis. 1.2.5.
 * @param apkUrl URL unduhan aset APK.
 * @param changelog catatan rilis untuk ditampilkan ke pengguna.
 * @param sha256 sidik jari SHA-256 APK bila diterbitkan, untuk verifikasi.
 */
data class AppUpdate(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val changelog: String,
    val sha256: String?
)

/**
 * versionCode aplikasi yang terpasang, aman di API 26-27.
 *
 * @param context konteks aplikasi.
 * @return versionCode terpasang, 0 bila tidak terbaca.
 */
fun currentVersionCode(context: Context): Long {
    val info = runCatching {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName, PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
    }.getOrNull() ?: return 0L
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.longVersionCode
    } else {
        @Suppress("DEPRECATION")
        info.versionCode.toLong()
    }
}

/**
 * versionName aplikasi yang terpasang.
 *
 * @param context konteks aplikasi.
 * @return versionName terpasang, kosong bila tidak terbaca.
 */
fun currentVersionName(context: Context): String = runCatching {
    @Suppress("DEPRECATION")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo(
            context.packageName, PackageManager.PackageInfoFlags.of(0)
        ).versionName
    } else {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }
}.getOrNull() ?: ""

/**
 * Urai respons GitHub Releases `releases/latest` menjadi [AppUpdate].
 *
 * @param json respons API GitHub.
 * @return update hasil urai, atau null bila bentuknya tidak sesuai
 *   konvensi (tanpa versionCode di catatan atau tanpa aset APK).
 */
fun parseGithubRelease(json: JSONObject): AppUpdate? {
    val versionName = json.optString("tag_name", "").trim().trimStart('v')
    if (versionName.isBlank()) return null
    val body = json.optString("body", "")
    val versionCode = Regex("""versionCode\s*[:=]\s*(\d+)""")
        .find(body)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
    val sha256 = Regex("""sha256\s*[:=]\s*([0-9a-fA-F]{64})""")
        .find(body)?.groupValues?.getOrNull(1)?.lowercase()
    val assets = json.optJSONArray("assets") ?: return null
    var apkUrl: String? = null
    for (i in 0 until assets.length()) {
        val asset = assets.optJSONObject(i) ?: continue
        val name = asset.optString("name", "")
        if (name.endsWith(".apk", ignoreCase = true)) {
            apkUrl = asset.optString("browser_download_url", "").takeIf { it.isNotBlank() }
            if (apkUrl != null) break
        }
    }
    if (apkUrl == null) return null
    return AppUpdate(versionCode, versionName, apkUrl, body.trim(), sha256)
}

/**
 * Urai berkas cadangan update.json menjadi [AppUpdate].
 *
 * @param json isi update.json.
 * @return update hasil urai, atau null bila field wajib tidak ada.
 */
fun parseUpdateJson(json: JSONObject): AppUpdate? {
    val versionCode = json.optLong("versionCode", 0L)
    val versionName = json.optString("versionName", "").trim()
    val apkUrl = json.optString("apkUrl", "").trim()
    if (versionCode <= 0 || versionName.isBlank() || apkUrl.isBlank()) return null
    val sha256 = json.optString("sha256", "").trim().lowercase()
        .takeIf { it.matches(Regex("[0-9a-f]{64}")) }
    return AppUpdate(
        versionCode, versionName, apkUrl,
        json.optString("changelog", "").trim(), sha256
    )
}

/**
 * Ambil JSON dari URL HTTPS dengan timeout 8 detik.
 *
 * @param url URL yang diambil.
 * @return JSON hasil ambil, atau null bila gagal/bukan HTTP 200.
 */
private fun getJson(url: String): JSONObject? = try {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8_000
        readTimeout = 8_000
        requestMethod = "GET"
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "BrankasAkun-Android")
    }
    if (conn.responseCode != HttpURLConnection.HTTP_OK) {
        conn.disconnect()
        null
    } else {
        conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }
    }
} catch (e: Exception) {
    null
}

/**
 * Cek apakah ada versi lebih baru, dari GitHub Releases dulu lalu
 * cadangan update.json. Panggil dari thread latar.
 *
 * @param context konteks aplikasi.
 * @return update yang lebih baru dari versi terpasang, atau null bila
 *   tidak ada / kedua sumber tidak terjangkau.
 */
fun checkForUpdate(context: Context): AppUpdate? {
    val installed = currentVersionCode(context)
    val fromGithub = getJson(
        "https://api.github.com/repos/${UpdateConfig.RELEASES_REPO}/releases/latest"
    )?.let { parseGithubRelease(it) }
    val update = fromGithub
        ?: getJson(UpdateConfig.UPDATE_JSON_URL)?.let { parseUpdateJson(it) }
        ?: return null
    return update.takeIf { it.versionCode > installed }
}

/**
 * Pengunduh APK update yang melaporkan progress (persentase, ukuran,
 * kecepatan) dan bisa dibatalkan dari thread lain. Berkas setengah
 * jadi selalu dibuang; APK tujuan hanya diganti sesudah unduhan utuh
 * dan sidik jari SHA-256 (bila diterbitkan) cocok.
 *
 * @param context konteks aplikasi.
 * @param update update yang akan diunduh.
 */
class UpdateDownloader(
    private val context: Context,
    private val update: AppUpdate
) {
    @Volatile
    private var connection: HttpURLConnection? = null

    @Volatile
    private var cancelled = false

    /**
     * Batalkan unduhan yang sedang berjalan; aman dipanggil dari
     * thread utama. Koneksi diputus supaya pembacaan yang macet
     * segera berhenti, bukan menunggu timeout.
     */
    fun cancel() {
        cancelled = true
        connection?.disconnect()
    }

    /**
     * Unduh APK ke cache aplikasi dan verifikasi SHA-256 bila
     * diterbitkan. Panggil dari thread latar.
     *
     * @param onProgress laporan progress berkala (paling sering tiap
     *   200 ms) dari thread latar; pemanggil yang memindahkannya ke
     *   thread utama untuk tampilan.
     * @return berkas APK hasil unduhan yang siap dipasang.
     * @throws DownloadCancelledException bila dibatalkan lewat [cancel].
     */
    fun download(onProgress: (DownloadProgress) -> Unit = {}): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "brankas-akun-update.apk")
        val tmp = File(dir, "brankas-akun-update.apk.tmp")
        val conn = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "BrankasAkun-Android")
        }
        connection = conn
        try {
            if (cancelled) throw DownloadCancelledException()
            require(conn.responseCode == HttpURLConnection.HTTP_OK) {
                "Unduhan gagal (HTTP ${conn.responseCode})"
            }
            val totalBytes = conn.contentLengthLong
            val speedMeter = DownloadSpeedMeter()
            var downloadedBytes = 0L
            var lastReportMs = 0L

            /**
             * Laporkan progress bila sudah waktunya (atau dipaksa pada
             * awal/akhir unduhan), lengkap dengan kecepatan halus.
             *
             * @param force true untuk melaporkan sekarang juga.
             */
            fun report(force: Boolean = false) {
                val nowMs = System.currentTimeMillis()
                if (!force && nowMs - lastReportMs < PROGRESS_INTERVAL_MS) return
                lastReportMs = nowMs
                onProgress(
                    DownloadProgress(
                        downloadedBytes,
                        totalBytes,
                        speedMeter.sample(downloadedBytes, nowMs)
                    )
                )
            }

            report(force = true)
            val digest = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled) throw DownloadCancelledException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloadedBytes += read
                        report()
                    }
                }
            }
            if (cancelled) throw DownloadCancelledException()
            report(force = true)
            require(downloadedBytes > 0) { "Unduhan kosong" }
            require(totalBytes <= 0 || downloadedBytes == totalBytes) {
                "Unduhan tidak lengkap (${formatBytes(downloadedBytes)} dari " +
                    "${formatBytes(totalBytes)}), coba lagi"
            }
            if (update.sha256 != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                require(actual == update.sha256) {
                    "Sidik jari APK tidak cocok, unduhan dibatalkan"
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return target
        } catch (e: Exception) {
            // Berkas setengah jadi tidak boleh tertinggal, apalagi terpasang.
            tmp.delete()
            if (cancelled && e !is DownloadCancelledException) {
                throw DownloadCancelledException()
            }
            throw e
        } finally {
            connection = null
            conn.disconnect()
        }
    }

    companion object {
        /** Jarak minimum antar laporan progress ke tampilan. */
        private const val PROGRESS_INTERVAL_MS = 200L
    }
}

/**
 * Unduh APK update ke cache aplikasi dan verifikasi SHA-256 bila
 * diterbitkan. Panggil dari thread latar.
 *
 * @param context konteks aplikasi.
 * @param update update yang akan diunduh.
 * @param onProgress laporan progress berkala dari thread latar.
 * @return berkas APK hasil unduhan yang siap dipasang.
 */
fun downloadUpdateApk(
    context: Context,
    update: AppUpdate,
    onProgress: (DownloadProgress) -> Unit = {}
): File = UpdateDownloader(context, update).download(onProgress)

/**
 * Apakah aplikasi sudah diizinkan memasang APK dari sumber ini.
 *
 * @param context konteks aplikasi.
 * @return true bila intent pasang boleh diluncurkan.
 */
fun canInstallPackages(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        context.packageManager.canRequestPackageInstalls()

/**
 * Luncurkan pemasang sistem untuk APK hasil unduhan.
 *
 * @param context konteks aplikasi/activity.
 * @param apk berkas APK dari [downloadUpdateApk].
 */
fun installUpdateApk(context: Context, apk: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(intent)
}

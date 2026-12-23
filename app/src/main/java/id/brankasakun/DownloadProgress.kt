package id.brankasakun

import kotlin.math.roundToLong

/**
 * Pengecualian unduhan yang dibatalkan pengguna, dibedakan dari
 * kegagalan jaringan supaya pesannya tidak membingungkan.
 */
class DownloadCancelledException : Exception("Unduhan dibatalkan")

/**
 * Keadaan unduhan pada satu saat, untuk ditampilkan sebagai
 * progress bar + ukuran + kecepatan.
 *
 * @param downloadedBytes byte yang sudah terunduh.
 * @param totalBytes total ukuran dari server, 0 atau negatif bila
 *   server tidak memberitahukannya (progress tak tentu).
 * @param bytesPerSecond kecepatan unduh saat ini yang sudah dihaluskan.
 */
data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long
) {
    /**
     * Persentase terunduh 0-100, atau null bila total tidak diketahui.
     */
    val percent: Int?
        get() = if (totalBytes > 0) {
            (downloadedBytes * 100 / totalBytes).toInt().coerceIn(0, 100)
        } else {
            null
        }
}

/**
 * Pengukur kecepatan unduh dengan penghalusan rata-rata bergerak
 * eksponensial, supaya angka yang ditampilkan tidak melompat-lompat
 * liar mengikuti potongan data yang datang tidak merata.
 */
class DownloadSpeedMeter {
    private var lastBytes: Long = -1
    private var lastTimeMs: Long = 0
    private var smoothedBytesPerSecond: Double = 0.0

    /**
     * Catat posisi unduhan terbaru dan hitung kecepatan halusnya.
     *
     * @param downloadedBytes byte terunduh sampai saat ini.
     * @param nowMs waktu sekarang dalam milidetik (jam monoton).
     * @return kecepatan halus dalam byte per detik, 0 sebelum ada
     *   dua sampel yang berjarak cukup.
     */
    fun sample(downloadedBytes: Long, nowMs: Long): Long {
        if (lastBytes < 0 || downloadedBytes < lastBytes) {
            // Sampel pertama atau unduhan mulai ulang dari awal.
            lastBytes = downloadedBytes
            lastTimeMs = nowMs
            smoothedBytesPerSecond = 0.0
            return 0
        }
        val elapsedMs = nowMs - lastTimeMs
        if (elapsedMs < MIN_SAMPLE_INTERVAL_MS) return smoothedBytesPerSecond.roundToLong()
        val instant = (downloadedBytes - lastBytes) * 1000.0 / elapsedMs
        smoothedBytesPerSecond = if (smoothedBytesPerSecond <= 0.0) {
            instant
        } else {
            smoothedBytesPerSecond * (1 - SMOOTHING_FACTOR) + instant * SMOOTHING_FACTOR
        }
        lastBytes = downloadedBytes
        lastTimeMs = nowMs
        return smoothedBytesPerSecond.roundToLong()
    }

    companion object {
        /** Jarak minimum antar sampel agar kecepatan tidak berisik. */
        private const val MIN_SAMPLE_INTERVAL_MS = 100L

        /** Bobot sampel terbaru pada rata-rata bergerak eksponensial. */
        private const val SMOOTHING_FACTOR = 0.3
    }
}

/**
 * Format ukuran byte ala Indonesia dengan koma desimal,
 * mis. 512 B, 350 KB, 2,1 MB.
 *
 * @param bytes ukuran dalam byte, negatif dianggap 0.
 * @return teks ukuran ringkas satu angka di belakang koma.
 */
fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0)
    if (safe < 1024) return "$safe B"
    val units = arrayOf("KB", "MB", "GB")
    var value = safe / 1024.0
    var unitIndex = 0
    while (value >= 1024 && unitIndex < units.lastIndex) {
        value /= 1024
        unitIndex++
    }
    val text = if (value >= 100) {
        "%.0f".format(value)
    } else {
        "%.1f".format(value).replace('.', ',')
    }
    return "$text ${units[unitIndex]}"
}

/**
 * Format kecepatan unduh, mis. 350 KB/dtk atau 1,2 MB/dtk.
 *
 * @param bytesPerSecond kecepatan dalam byte per detik.
 * @return teks kecepatan ringkas.
 */
fun formatSpeed(bytesPerSecond: Long): String =
    if (bytesPerSecond <= 0) "0 KB/dtk" else "${formatBytes(bytesPerSecond)}/dtk"

/**
 * Satu baris keterangan progress unduhan, mis.
 * "45% • 1,9 MB dari 4,1 MB • 350 KB/dtk". Bila total tidak
 * diketahui, persentase dan total ditiadakan.
 *
 * @param progress keadaan unduhan saat ini.
 * @return teks keterangan siap tampil.
 */
fun formatDownloadProgress(progress: DownloadProgress): String {
    val size = if (progress.totalBytes > 0) {
        "${formatBytes(progress.downloadedBytes)} dari ${formatBytes(progress.totalBytes)}"
    } else {
        formatBytes(progress.downloadedBytes)
    }
    val percent = progress.percent?.let { "$it% • " } ?: ""
    return "$percent$size • ${formatSpeed(progress.bytesPerSecond)}"
}

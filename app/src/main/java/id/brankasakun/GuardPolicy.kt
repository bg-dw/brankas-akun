package id.brankasakun

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong

/**
 * Token generasi sesi: naik setiap brankas dikunci/dihancurkan, sehingga
 * hasil pekerjaan latar dari sesi lama tidak pernah diterapkan ke sesi
 * berikutnya.
 */
class SessionGeneration {
    private val value = AtomicLong(0)

    /** @return token generasi yang berlaku sekarang. */
    fun current(): Long = value.get()

    /** Naikkan generasi; semua token lama langsung tidak berlaku. */
    fun invalidate() {
        value.incrementAndGet()
    }

    /**
     * @param token token yang ditangkap saat pekerjaan dimulai.
     * @return true bila token masih generasi yang berlaku.
     */
    fun isCurrent(token: Long): Boolean = value.get() == token
}

/**
 * Baca seluruh aliran dengan batas keras, per potongan. Aliran yang
 * melewati batas ditolak begitu batas terlampaui, tanpa menunggu
 * seluruhnya masuk memori.
 *
 * @param input aliran yang dibaca; tidak ditutup di sini.
 * @param maxBytes batas maksimum byte yang diterima.
 * @param label nama berkas untuk pesan kesalahan.
 * @return isi aliran.
 */
fun readBytesCapped(input: InputStream, maxBytes: Long, label: String): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        require(total <= maxBytes) {
            "$label terlalu besar (maks ${maxBytes / (1024 * 1024)} MB)"
        }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

/**
 * Apakah PIN termasuk yang mudah ditebak: daftar hitam umum, semua
 * digit sama, urutan naik/turun, atau pola berulang.
 *
 * @param pin PIN yang diperiksa.
 * @return true bila PIN harus ditolak.
 */
fun isWeakPin(pin: String): Boolean {
    if (pin.length != 6 || !pin.all { it.isDigit() }) return true
    if (pin in WEAK_PINS) return true
    val digits = pin.map { it - '0' }
    if (digits.all { it == digits[0] }) return true
    val steps = digits.zipWithNext { a, b -> b - a }
    if (steps.all { it == 1 } || steps.all { it == -1 }) return true
    if (pin.substring(0, 2).repeat(3) == pin) return true
    if (pin.substring(0, 3).repeat(2) == pin) return true
    return false
}

/** PIN umum yang selalu ditolak di semua jalur pembuatan PIN. */
private val WEAK_PINS = setOf(
    "123456", "654321", "111111", "000000", "123123", "121212",
    "112233", "123321", "012345", "543210", "111222", "123654",
    "777777", "888888", "999999", "666666", "101010", "202020",
    "112211", "123000", "100000", "200000", "520131", "131452"
)

/**
 * Validasi parameter berkas PIN lokal sebelum dipakai: iterasi dan
 * ukuran salt/IV/ciphertext harus dalam rentang wajar formatnya,
 * supaya berkas rusak/jahat tidak membuat aplikasi menggantung atau
 * membuka dengan parameter lemah.
 *
 * @param version versi format berkas PIN.
 * @param iterations iterasi PBKDF2 tersimpan.
 * @param saltSize ukuran salt byte.
 * @param innerIvSize ukuran IV lapisan PIN byte (format v2).
 * @param wrappedIvSize ukuran IV lapisan Keystore byte.
 * @param wrappedKeySize ukuran ciphertext lapisan Keystore byte.
 * @param hashSize ukuran hash PIN byte (format v1, 0 pada v2).
 * @return true bila semua parameter wajar.
 */
fun pinParamsValid(
    version: Int,
    iterations: Int,
    saltSize: Int,
    innerIvSize: Int,
    wrappedIvSize: Int,
    wrappedKeySize: Int,
    hashSize: Int
): Boolean {
    if (iterations !in 50_000..1_000_000) return false
    if (saltSize !in 16..64) return false
    if (wrappedIvSize != 12) return false
    return if (version >= 2) {
        // Lapisan dalam: IV 12, ciphertext 32 kunci + 16 tag = 48;
        // lapisan Keystore membungkusnya: 48 + 16 tag = 64.
        innerIvSize == 12 && wrappedKeySize == 64
    } else {
        // Format v1: hash 32 byte, bungkusan Keystore 32 kunci + 16 tag.
        hashSize == 32 && wrappedKeySize == 48
    }
}

/**
 * Apakah URL unduhan update boleh dipakai: wajib HTTPS dan host
 * GitHub yang dikenal, tanpa user-info atau port khusus.
 *
 * @param url URL calon unduhan APK.
 * @return true bila URL memenuhi syarat.
 */
fun isAllowedUpdateUrl(url: String): Boolean {
    val parsed = runCatching { URL(url) }.getOrNull() ?: return false
    return parsed.protocol == "https" &&
        parsed.host.lowercase(Locale.ROOT) in UPDATE_HOSTS &&
        parsed.userInfo == null &&
        (parsed.port == -1 || parsed.port == 443)
}

/** Host GitHub yang boleh melayani unduhan update. */
private val UPDATE_HOSTS = setOf(
    "github.com",
    "objects.githubusercontent.com",
    "raw.githubusercontent.com"
)

/**
 * Putuskan apakah arsip APK unduhan boleh dipasang: paket sama,
 * versionCode lebih tinggi (dan sama dengan yang diumumkan bila
 * diketahui), dan sertifikat penandatangan sama persis dengan
 * aplikasi terpasang.
 *
 * @param archivePackage packageName arsip APK.
 * @param archiveVersionCode versionCode arsip APK.
 * @param archiveCerts sidik jari sertifikat penandatangan arsip.
 * @param installedPackage packageName aplikasi terpasang.
 * @param installedVersionCode versionCode aplikasi terpasang.
 * @param installedCerts sidik jari sertifikat aplikasi terpasang.
 * @param expectedVersionCode versionCode yang diumumkan, 0 bila bebas.
 * @return true bila arsip boleh dipasang.
 */
fun isUpdateArchiveAcceptable(
    archivePackage: String?,
    archiveVersionCode: Long,
    archiveCerts: Set<String>,
    installedPackage: String,
    installedVersionCode: Long,
    installedCerts: Set<String>,
    expectedVersionCode: Long = 0L
): Boolean =
    archivePackage == installedPackage &&
        archiveVersionCode > installedVersionCode &&
        (expectedVersionCode <= 0L || archiveVersionCode == expectedVersionCode) &&
        archiveCerts.isNotEmpty() &&
        archiveCerts == installedCerts

/**
 * Urai waktu ubah Drive (RFC 3339) secara toleran: dengan atau tanpa
 * milidetik, akhiran Z atau offset zona.
 *
 * @param value teks modifiedTime dari Drive API.
 * @return epoch milidetik, 0 bila tidak terbaca.
 */
fun parseDriveModifiedTime(value: String): Long {
    val text = value.trim()
    if (text.isEmpty()) return 0L
    // Samakan pecahan detik ke tepat tiga digit supaya satu pola cukup.
    val normalized = FRACTION_REGEX.replace(text) { match ->
        "." + match.groupValues[1].padEnd(3, '0').take(3)
    }
    val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX"
    )
    for (pattern in patterns) {
        val format = SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }
        runCatching { format.parse(normalized)?.time }.getOrNull()?.let { return it }
    }
    return 0L
}

/** Pecahan detik pada waktu RFC 3339. */
private val FRACTION_REGEX = Regex("""\.(\d+)""")

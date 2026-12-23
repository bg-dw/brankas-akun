package id.brankasakun

import kotlin.math.roundToInt

/**
 * Pilihan ukuran elemen antarmuka: Kecil, Normal, Besar.
 *
 * Seluruh ukuran UI aplikasi ini dibangun dari dp/sp (padding, tinggi
 * tombol/input, ukuran teks, radius, jarak), jadi menskalakan density
 * layar menskalakan semuanya sekaligus secara konsisten, termasuk
 * dialog. Besar adalah tampilan asal persis (faktor 1,0) dan menjadi
 * bawaan supaya pembaruan tidak mengubah tampilan tanpa diminta;
 * Normal dan Kecil bertahap lebih ringkas.
 *
 * @property key nilai yang disimpan di preferensi.
 * @property label nama pilihan yang ditampilkan ke pengguna.
 * @property factor pengali density terhadap density bawaan perangkat.
 */
enum class ElementSize(val key: String, val label: String, val factor: Float) {
    KECIL("kecil", "Kecil", 0.75f),
    NORMAL("normal", "Normal", 0.875f),
    BESAR("besar", "Besar", 1.0f);

    companion object {
        /**
         * Terjemahkan nilai preferensi menjadi pilihan ukuran.
         *
         * @param key nilai tersimpan, boleh null/kosong/tidak dikenal.
         * @return pilihan yang cocok, atau [BESAR] sebagai bawaan aman.
         */
        fun fromKey(key: String?): ElementSize =
            entries.firstOrNull { it.key == key } ?: BESAR
    }
}

/**
 * Hitung densityDpi hasil skala ukuran elemen dari density bawaan.
 * Selalu dihitung dari nilai bawaan perangkat (bukan dari nilai yang
 * sudah diskalakan) supaya berganti pilihan berkali-kali tidak menumpuk.
 *
 * @param baseDensityDpi densityDpi bawaan perangkat sebelum diskalakan.
 * @param size pilihan ukuran elemen yang berlaku.
 * @return densityDpi yang harus dipasang ke konfigurasi layar.
 */
fun scaledDensityDpi(baseDensityDpi: Int, size: ElementSize): Int =
    (baseDensityDpi * size.factor).roundToInt().coerceAtLeast(1)

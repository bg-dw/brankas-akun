package id.brankasakun

import java.util.Locale

/**
 * Indeks pencarian akun yang dibangun sekali saat brankas terbuka (atau
 * sesudah data berubah), bukan dihitung ulang tiap ketikan.
 *
 * Setiap akun dinormalisasi sekali menjadi satu string gabungan huruf
 * kecil (layanan, username, kategori, URL, catatan) dan daftar diurutkan
 * sekali menurut nama layanan. Pencarian sesudahnya hanya memindai
 * string yang sudah jadi — tanpa alokasi lowercase per akun per ketik —
 * sehingga 10.000+ akun tetap terasa seketika. Indeks hanya hidup di
 * memori selama brankas terbuka dan dibuang saat brankas dikunci;
 * format vault/enkripsi tidak berubah.
 *
 * @param accounts daftar akun hasil dekripsi saat indeks dibangun.
 */
class AccountSearchIndex(accounts: List<AccountItem>) {

    /** Akun terurut nama layanan, urutan tampil bawaan. Kunci urut
     *  dihitung sekali per akun (decorate-sort), bukan per perbandingan. */
    private val sorted: List<AccountItem> = accounts
        .map { Triple(it.service.lowercase(Locale.ROOT), it.username.lowercase(Locale.ROOT), it) }
        .sortedWith(compareBy({ it.first }, { it.second }))
        .map { it.third }

    /** String pencarian ternormalisasi, sejajar indeks dengan [sorted]. */
    private val haystacks: Array<String> = Array(sorted.size) { i ->
        val a = sorted[i]
        buildString {
            append(a.service.lowercase(Locale.ROOT)); append('\n')
            append(a.username.lowercase(Locale.ROOT)); append('\n')
            append(a.category.lowercase(Locale.ROOT)); append('\n')
            append(a.url.lowercase(Locale.ROOT)); append('\n')
            append(a.note.lowercase(Locale.ROOT))
        }
    }

    /** Jumlah akun dalam indeks. */
    val size: Int get() = sorted.size

    /**
     * Cari akun yang cocok dengan [query].
     *
     * Query dipecah per kata; semua kata harus muncul (AND) sebagai
     * substring di field mana pun, jadi "gmail budi" menemukan akun
     * Gmail milik budi. Query kosong mengembalikan semua akun terurut.
     * Aman dipanggil dari thread latar; tidak menyentuh UI.
     *
     * @param query teks pencarian pengguna.
     * @return akun yang cocok, terurut nama layanan.
     */
    fun search(query: String): List<AccountItem> {
        val tokens = query.trim().lowercase(Locale.ROOT).split(WHITESPACE).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return sorted
        val result = ArrayList<AccountItem>()
        for (i in haystacks.indices) {
            val haystack = haystacks[i]
            var match = true
            for (token in tokens) {
                if (!haystack.contains(token)) { match = false; break }
            }
            if (match) result.add(sorted[i])
        }
        return result
    }

    private companion object {
        /** Pemisah kata query, dikompilasi sekali. */
        val WHITESPACE = Regex("\\s+")
    }
}

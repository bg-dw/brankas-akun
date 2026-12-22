package id.brankasakun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tes indeks pencarian akun, termasuk benchmark skala 10.000 dan 50.000
 * akun sintetis supaya janji "tidak freeze" terukur, bukan dugaan.
 */
class AccountSearchTest {

    /**
     * Buat [count] akun sintetis bervariasi untuk tes skala.
     *
     * @param count jumlah akun.
     * @return daftar akun sintetis.
     */
    private fun synthetic(count: Int): List<AccountItem> = (0 until count).map { i ->
        AccountItem(
            service = "Layanan ${i % 500} cabang ${i % 37}",
            url = "https://situs$i.example.com/login",
            username = "pengguna$i@contoh.id",
            password = "rahasia$i",
            category = if (i % 3 == 0) "Kerja" else "Pribadi",
            note = "catatan nomor $i untuk keperluan uji"
        )
    }

    /** Query kosong mengembalikan semua, terurut nama layanan. */
    @Test
    fun emptyQueryReturnsAllSorted() {
        val index = AccountSearchIndex(
            listOf(
                AccountItem(service = "Zebra", username = "a", password = "x"),
                AccountItem(service = "alpha", username = "b", password = "x")
            )
        )
        assertEquals(listOf("alpha", "Zebra"), index.search("").map { it.service })
        assertEquals(2, index.search("   ").size)
    }

    /** Semua kata query harus cocok (AND), lintas field, tak peka huruf. */
    @Test
    fun multiTokenAndAcrossFields() {
        val index = AccountSearchIndex(synthetic(1_000))
        val hits = index.search("LAYANAN pengguna42@")
        assertEquals(1, hits.size)
        assertEquals("pengguna42@contoh.id", hits[0].username)
        assertTrue(index.search("layanan tidakada").isEmpty())
        // Catatan ikut dicari.
        assertEquals(1, index.search("nomor 777 untuk").size)
    }

    /**
     * Benchmark 10.000 akun: bangun indeks + beberapa pencarian harus
     * jauh di bawah ambang terasa-lambat. Angka dicetak untuk laporan.
     */
    @Test
    fun benchmark10k() = benchmark(10_000)

    /** Benchmark 50.000 akun, lima kali target Ayah. */
    @Test
    fun benchmark50k() = benchmark(50_000)

    /**
     * Ukur waktu bangun indeks dan pencarian pada [count] akun.
     *
     * @param count jumlah akun sintetis.
     */
    private fun benchmark(count: Int) {
        val accounts = synthetic(count)
        // Pemanasan JIT supaya angka bukan biaya kelas pertama kali dimuat.
        AccountSearchIndex(accounts.take(100)).search("layanan")

        val buildStart = System.nanoTime()
        val index = AccountSearchIndex(accounts)
        val buildMs = (System.nanoTime() - buildStart) / 1_000_000

        val queries = listOf("layanan", "pengguna999@", "kerja cabang 12", "tidakditemukan", "")
        val samplesMs = mutableListOf<Long>()
        var totalHits = 0
        repeat(5) {
            for (q in queries) {
                val start = System.nanoTime()
                totalHits += index.search(q).size
                samplesMs += (System.nanoTime() - start) / 1_000_000
            }
        }
        samplesMs.sort()
        val medianMs = samplesMs[samplesMs.size / 2]
        val worstMs = samplesMs.last()
        println("BENCH akun=$count bangunIndeks=${buildMs}ms pencarianMedian=${medianMs}ms pencarianTerburuk=${worstMs}ms totalHasil=$totalHits")
        // Ambang pada median: VM bersama berisik (GC/jadwal CPU), satu
        // sampel terburuk bukan ukuran kelancaran di HP.
        assertTrue("bangun indeks $count akun ${buildMs}ms", buildMs < 2_000)
        assertTrue("pencarian median $count akun ${medianMs}ms", medianMs < 100)
    }
}

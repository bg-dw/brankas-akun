package id.brankasakun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tes skala ukuran elemen Kecil/Normal/Besar. */
class UiScaleTest {

    /** Besar adalah tampilan asal persis: density tidak berubah. */
    @Test
    fun besarTidakMengubahDensity() {
        assertEquals(1.0f, ElementSize.BESAR.factor, 0.0f)
        assertEquals(420, scaledDensityDpi(420, ElementSize.BESAR))
        assertEquals(320, scaledDensityDpi(320, ElementSize.BESAR))
    }

    /** Normal dan Kecil bertahap lebih ringkas dari Besar. */
    @Test
    fun normalDanKecilLebihRingkasBertahap() {
        assertTrue(ElementSize.KECIL.factor < ElementSize.NORMAL.factor)
        assertTrue(ElementSize.NORMAL.factor < ElementSize.BESAR.factor)
        // Perangkat 420dpi: Normal 368dpi (87,5%), Kecil 315dpi (75%).
        assertEquals(368, scaledDensityDpi(420, ElementSize.NORMAL))
        assertEquals(315, scaledDensityDpi(420, ElementSize.KECIL))
    }

    /** Skala selalu dari density bawaan, berganti pilihan tidak menumpuk. */
    @Test
    fun skalaTidakMenumpuk() {
        val base = 420
        val kecil = scaledDensityDpi(base, ElementSize.KECIL)
        // Kembali ke Besar dari nilai bawaan yang sama: persis asal.
        assertEquals(base, scaledDensityDpi(base, ElementSize.BESAR))
        assertTrue(kecil < base)
    }

    /** Nilai preferensi tidak dikenal jatuh ke Besar yang aman. */
    @Test
    fun kunciTidakDikenalJatuhKeBesar() {
        assertEquals(ElementSize.KECIL, ElementSize.fromKey("kecil"))
        assertEquals(ElementSize.NORMAL, ElementSize.fromKey("normal"))
        assertEquals(ElementSize.BESAR, ElementSize.fromKey("besar"))
        assertEquals(ElementSize.BESAR, ElementSize.fromKey(null))
        assertEquals(ElementSize.BESAR, ElementSize.fromKey(""))
        assertEquals(ElementSize.BESAR, ElementSize.fromKey("raksasa"))
    }

    /** Density sangat rendah tidak menghasilkan nol/negatif. */
    @Test
    fun densityRendahTetapPositif() {
        assertTrue(scaledDensityDpi(120, ElementSize.KECIL) >= 1)
        assertEquals(90, scaledDensityDpi(120, ElementSize.KECIL))
    }
}

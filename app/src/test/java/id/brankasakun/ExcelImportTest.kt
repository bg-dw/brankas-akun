package id.brankasakun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Tes parser Excel impor akun format baru.
 */
class ExcelImportTest {

    /**
     * Rakit byte .xlsx sederhana dari XML sheet dan shared strings.
     *
     * @param sheetXml isi xl/worksheets/sheet1.xml.
     * @param sharedStrings daftar string bersama, boleh kosong.
     * @return byte file .xlsx.
     */
    private fun xlsx(sheetXml: String, sharedStrings: List<String> = emptyList()): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("xl/worksheets/sheet1.xml", sheetXml)
            if (sharedStrings.isNotEmpty()) {
                val items = sharedStrings.joinToString("") { "<si><t>$it</t></si>" }
                add("xl/sharedStrings.xml", """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">$items</sst>""")
            }
        }
        return out.toByteArray()
    }

    /**
     * Sel shared string untuk XML sheet tes.
     *
     * @param ref referensi sel, mis. B2.
     * @param index indeks shared string.
     * @return XML sel.
     */
    private fun s(ref: String, index: Int) = """<c r="$ref" t="s"><v>$index</v></c>"""

    @Test
    fun `format baru shared strings terbaca dan baris kosong dilewati`() {
        val strings = listOf(
            "no", "username", "password", "web/note",
            "budi@email.com", "rahasia1", "Gmail — https://mail.google.com — utama",
            "siti", "rahasia2", "Bank Contoh"
        )
        val sheet = """<worksheet><sheetData>
            <row r="1">${s("A1", 0)}${s("B1", 1)}${s("C1", 2)}${s("D1", 3)}</row>
            <row r="2"><c r="A2"><v>1</v></c>${s("B2", 4)}${s("C2", 5)}${s("D2", 6)}</row>
            <row r="3"></row>
            <row r="4"><c r="A4"><v>3</v></c>${s("B4", 7)}${s("C4", 8)}${s("D4", 9)}</row>
            <row r="5"><c r="A5"><v>4</v></c>${s("B5", 7)}</row>
        </sheetData></worksheet>"""
        val result = ExcelImport.parse(xlsx(sheet, strings), emptyList())
        assertEquals(2, result.accounts.size)
        assertEquals("Gmail", result.accounts[0].service)
        assertEquals("https://mail.google.com", result.accounts[0].url)
        assertEquals("budi@email.com", result.accounts[0].username)
        assertEquals("rahasia1", result.accounts[0].password)
        assertEquals("Bank Contoh", result.accounts[1].service)
        assertEquals(1, result.skippedEmpty)
        assertEquals(0, result.skippedDuplicate)
    }

    @Test
    fun `password angka dan inline string tidak berubah bentuk`() {
        val sheet = """<worksheet><sheetData>
            <row r="1">
              <c r="A1" t="inlineStr"><is><t>no</t></is></c>
              <c r="B1" t="inlineStr"><is><t>username</t></is></c>
              <c r="C1" t="inlineStr"><is><t>password</t></is></c>
              <c r="D1" t="inlineStr"><is><t>web/note</t></is></c>
            </row>
            <row r="2">
              <c r="A2"><v>1</v></c>
              <c r="B2" t="inlineStr"><is><t>user1</t></is></c>
              <c r="C2"><v>12345.0</v></c>
              <c r="D2" t="inlineStr"><is><t>https://contoh.com/login</t></is></c>
            </row>
        </sheetData></worksheet>"""
        val result = ExcelImport.parse(xlsx(sheet), emptyList())
        assertEquals(1, result.accounts.size)
        assertEquals("12345", result.accounts[0].password)
        assertEquals("contoh.com", result.accounts[0].service)
    }

    @Test
    fun `duplikat persis dengan vault dilewati`() {
        val existing = listOf(
            AccountItem(service = "Gmail", username = "budi@email.com", password = "rahasia1")
        )
        val strings = listOf(
            "no", "username", "password", "web/note",
            "budi@email.com", "rahasia1", "Gmail"
        )
        val sheet = """<worksheet><sheetData>
            <row r="1">${s("A1", 0)}${s("B1", 1)}${s("C1", 2)}${s("D1", 3)}</row>
            <row r="2"><c r="A2"><v>1</v></c>${s("B2", 4)}${s("C2", 5)}${s("D2", 6)}</row>
        </sheetData></worksheet>"""
        val result = ExcelImport.parse(xlsx(sheet, strings), existing)
        assertEquals(0, result.accounts.size)
        assertEquals(1, result.skippedDuplicate)
    }

    @Test
    fun `template kosong terbaca kembali sebagai satu contoh`() {
        val result = ExcelImport.parse(ExcelImport.templateBytes(), emptyList())
        assertEquals(1, result.accounts.size)
        assertEquals("contoh@email.com", result.accounts[0].username)
        assertTrue(result.accounts[0].url.startsWith("https://"))
    }
}

package id.brankasakun

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Hasil membaca file Excel impor akun format baru
 * (kolom no, username, password, web/note; baris pertama header).
 *
 * @property accounts akun siap masuk vault.
 * @property skippedEmpty baris kosong/rusak yang dilewati.
 * @property skippedDuplicate baris yang sama persis dengan akun yang
 * sudah ada di vault atau baris sebelumnya di file yang sama.
 */
data class ExcelImportResult(
    val accounts: List<AccountItem>,
    val skippedEmpty: Int,
    val skippedDuplicate: Int
)

/**
 * Parser dan penulis .xlsx ringan tanpa dependensi tambahan.
 *
 * Format .xlsx pada dasarnya zip berisi XML, jadi cukup dibaca dengan
 * ZipInputStream + parser XML bawaan. Apache POI sengaja tidak dipakai:
 * ukurannya belasan MB dan menambah banyak method, padahal kebutuhan
 * aplikasi ini hanya membaca satu sheet empat kolom dan menulis
 * template kosong.
 */
object ExcelImport {

    private const val MAX_XLSX_BYTES = 10 * 1024 * 1024
    private const val MAX_ROWS = 5000

    /**
     * Baca akun dari byte file .xlsx format baru.
     *
     * Kolom dikenali dari header (username, password, web/note beserta
     * sinonimnya); bila header tidak dikenali dipakai urutan baku
     * username, password, web/note pada kolom B, C, D. Baris kosong
     * atau tanpa username dan password dilewati dan dihitung, bukan
     * menggagalkan seluruh impor.
     *
     * @param bytes isi file .xlsx.
     * @param existing akun yang sudah ada di vault, untuk dedup persis.
     * @return akun siap impor beserta hitungan baris yang dilewati.
     */
    fun parse(bytes: ByteArray, existing: List<AccountItem>): ExcelImportResult {
        require(bytes.size <= MAX_XLSX_BYTES) { "File Excel terlalu besar" }
        val entries = unzip(bytes)
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) }
            ?: emptyList()
        val sheetName = entries.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sorted()
            .firstOrNull()
            ?: throw IllegalArgumentException("Sheet Excel tidak ditemukan")
        val rows = parseSheet(entries.getValue(sheetName), sharedStrings)
        require(rows.size <= MAX_ROWS) { "Baris Excel terlalu banyak" }

        val headerIndex = rows.indexOfFirst { row -> row.values.any { it.isNotBlank() } }
        if (headerIndex < 0) return ExcelImportResult(emptyList(), 0, 0)
        val columns = detectColumns(rows[headerIndex])
        val dataRows = if (columns.fromHeader) rows.drop(headerIndex + 1) else rows.drop(headerIndex)

        val seen = existing.map { dedupKey(it.username, it.password, it.service) }.toMutableSet()
        val accounts = mutableListOf<AccountItem>()
        var skippedEmpty = 0
        var skippedDuplicate = 0
        for (row in dataRows) {
            val username = row[columns.username].orEmpty()
            val password = row[columns.password].orEmpty()
            val webNote = row[columns.webNote].orEmpty()
            if (username.isBlank() && password.isBlank()) {
                if (row.values.any { it.isNotBlank() }) skippedEmpty++
                continue
            }
            if (username.isBlank() || password.isBlank()) {
                skippedEmpty++
                continue
            }
            val service = serviceFrom(webNote)
            if (!seen.add(dedupKey(username, password, service))) {
                skippedDuplicate++
                continue
            }
            accounts += AccountItem(
                service = service,
                url = urlFrom(webNote),
                username = username,
                password = password,
                note = if (webNote == service) "" else webNote
            )
        }
        return ExcelImportResult(accounts, skippedEmpty, skippedDuplicate)
    }

    /**
     * Buat file template Excel kosong format baru: header
     * no, username, password, web/note plus satu baris contoh.
     *
     * @return byte file .xlsx siap disimpan/dibagikan.
     */
    fun templateBytes(): ByteArray {
        val sheet = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            append("""<cols><col min="1" max="1" width="6"/><col min="2" max="2" width="34"/>""")
            append("""<col min="3" max="3" width="34"/><col min="4" max="4" width="70"/></cols>""")
            append("<sheetData>")
            append(rowXml(1, listOf("no", "username", "password", "web/note")))
            append(rowXml(2, listOf("1", "contoh@email.com", "password-contoh", "Nama Web — https://contoh.com — catatan")))
            append("</sheetData></worksheet>")
        }
        val entries = linkedMapOf(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Akun" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/worksheets/sheet1.xml" to sheet
        )
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /**
     * Susun satu baris sheet template sebagai sel teks inline.
     *
     * @param rowNumber nomor baris mulai 1.
     * @param values nilai sel kolom A sampai D.
     * @return XML baris.
     */
    private fun rowXml(rowNumber: Int, values: List<String>): String = buildString {
        append("""<row r="$rowNumber">""")
        values.forEachIndexed { index, value ->
            val ref = "${'A' + index}$rowNumber"
            append("""<c r="$ref" t="inlineStr"><is><t xml:space="preserve">""")
            append(escapeXml(value))
            append("</t></is></c>")
        }
        append("</row>")
    }

    /**
     * Escape karakter khusus XML pada nilai sel template.
     *
     * @param value teks mentah.
     * @return teks aman dimasukkan ke XML.
     */
    private fun escapeXml(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    /**
     * Kunci dedup persis satu akun.
     *
     * @param username username akun.
     * @param password password akun.
     * @param service nama layanan akun.
     * @return kunci gabungan untuk perbandingan persis.
     */
    private fun dedupKey(username: String, password: String, service: String): String =
        "$service\u0000$username\u0000$password"

    /**
     * Turunkan nama layanan dari kolom web/note: bagian pertama sebelum
     * pemisah " — ", atau host bila isinya URL, dibatasi 60 karakter.
     *
     * @param webNote isi kolom web/note.
     * @return nama layanan; "Akun impor" bila kolom kosong.
     */
    private fun serviceFrom(webNote: String): String {
        val first = webNote.split(" — ").firstOrNull()?.trim().orEmpty()
        if (first.isBlank()) return "Akun impor"
        val host = Regex("""^(?:https?://)?(?:www\.)?([^/\s]+)""").find(first)?.groupValues?.get(1)
        val name = if (first.contains("://") && host != null) host else first
        return name.take(60)
    }

    /**
     * Ambil URL pertama dari kolom web/note bila ada.
     *
     * @param webNote isi kolom web/note.
     * @return URL pertama, atau string kosong.
     */
    private fun urlFrom(webNote: String): String =
        Regex("""https?://[^\s—]+""").find(webNote)?.value.orEmpty()

    /** Pemetaan kolom hasil deteksi header atau urutan baku. */
    private data class Columns(
        val username: Int,
        val password: Int,
        val webNote: Int,
        val fromHeader: Boolean
    )

    /**
     * Kenali kolom username/password/web-note dari baris header;
     * sinonim Indonesia dan Inggris diterima. Bila username atau
     * password tidak ditemukan, pakai urutan baku kolom B, C, D.
     *
     * @param header baris pertama yang tidak kosong (indeks kolom 0-based).
     * @return pemetaan kolom.
     */
    private fun detectColumns(header: Map<Int, String>): Columns {
        fun find(vararg names: String): Int? = header.entries
            .firstOrNull { it.value.trim().lowercase() in names }?.key
        val username = find("username", "pengguna", "email", "user", "nama pengguna")
        val password = find("password", "kata sandi", "sandi", "pass")
        val webNote = find("web/note", "web", "note", "catatan", "situs", "layanan", "website")
        return if (username != null && password != null) {
            Columns(username, password, webNote ?: (maxOf(username, password) + 1), true)
        } else {
            Columns(1, 2, 3, false)
        }
    }

    /**
     * Bongkar zip .xlsx menjadi peta nama entri ke byte, dengan batas
     * ukuran total agar file jahat tidak menghabiskan memori.
     *
     * @param bytes isi file .xlsx.
     * @return peta entri zip.
     */
    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val entries = mutableMapOf<String, ByteArray>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val data = zip.readBytes()
                    total += data.size
                    require(total <= MAX_XLSX_BYTES) { "Isi Excel terlalu besar" }
                    entries[entry.name] = data
                }
                entry = zip.nextEntry
            }
        }
        require(entries.isNotEmpty()) { "File bukan Excel .xlsx" }
        return entries
    }

    /**
     * Urai xl/sharedStrings.xml menjadi daftar string bersama; satu
     * entri bisa terdiri dari beberapa potongan teks (rich text).
     *
     * @param xml byte sharedStrings.xml.
     * @return daftar string sesuai urutan indeksnya.
     */
    private fun parseSharedStrings(xml: ByteArray): List<String> {
        val doc = parseXml(xml)
        val items = doc.getElementsByTagName("si")
        return (0 until items.length).map { i ->
            val texts = (items.item(i) as Element).getElementsByTagName("t")
            buildString {
                for (j in 0 until texts.length) append(texts.item(j).textContent)
            }
        }
    }

    /**
     * Urai sheet menjadi daftar baris; tiap baris peta indeks kolom
     * 0-based ke teks sel. Sel shared string, inline string, teks
     * formula, boolean, dan angka ditangani; angka bulat ditulis
     * tanpa ".0" supaya password angka tidak berubah bentuk.
     *
     * @param xml byte sheet XML.
     * @param sharedStrings daftar string bersama.
     * @return baris-baris sheet berurutan.
     */
    private fun parseSheet(xml: ByteArray, sharedStrings: List<String>): List<Map<Int, String>> {
        val doc = parseXml(xml)
        val rowNodes = doc.getElementsByTagName("row")
        val rows = mutableListOf<Map<Int, String>>()
        for (i in 0 until rowNodes.length) {
            val cells = (rowNodes.item(i) as Element).getElementsByTagName("c")
            val row = mutableMapOf<Int, String>()
            for (j in 0 until cells.length) {
                val cell = cells.item(j) as Element
                val column = columnIndex(cell.getAttribute("r")) ?: j
                row[column] = cellText(cell, sharedStrings)
            }
            rows += row
        }
        return rows
    }

    /**
     * Ambil teks satu sel sheet sesuai tipe selnya.
     *
     * @param cell elemen sel `<c>`.
     * @param sharedStrings daftar string bersama.
     * @return teks sel; kosong bila sel tidak berisi nilai.
     */
    private fun cellText(cell: Element, sharedStrings: List<String>): String {
        val type = cell.getAttribute("t")
        if (type == "inlineStr") {
            val texts = cell.getElementsByTagName("t")
            return buildString {
                for (j in 0 until texts.length) append(texts.item(j).textContent)
            }
        }
        val value = cell.getElementsByTagName("v").item(0)?.textContent ?: return ""
        return when (type) {
            "s" -> sharedStrings.getOrNull(value.trim().toIntOrNull() ?: -1).orEmpty()
            "b" -> if (value.trim() == "1") "TRUE" else "FALSE"
            "str", "e" -> value
            else -> numericText(value)
        }
    }

    /**
     * Rapikan teks sel angka: "12345.0" menjadi "12345", selebihnya
     * dibiarkan apa adanya.
     *
     * @param value teks nilai angka dari XML.
     * @return teks angka tanpa ekor .0 yang tidak perlu.
     */
    private fun numericText(value: String): String {
        val number = value.trim().toDoubleOrNull() ?: return value
        return if (number == number.toLong().toDouble() && kotlin.math.abs(number) < 1e15) {
            number.toLong().toString()
        } else {
            value.trim()
        }
    }

    /**
     * Ubah referensi sel seperti "AB12" menjadi indeks kolom 0-based.
     *
     * @param ref atribut r sel, boleh kosong.
     * @return indeks kolom, atau null bila referensi tidak ada.
     */
    private fun columnIndex(ref: String): Int? {
        val letters = ref.takeWhile { it.isLetter() }
        if (letters.isEmpty()) return null
        var index = 0
        for (ch in letters.uppercase()) index = index * 26 + (ch - 'A' + 1)
        return index - 1
    }

    /**
     * Parse XML dengan DOCTYPE dimatikan agar file Excel jahat tidak
     * bisa memakai entitas eksternal (XXE).
     *
     * @param xml byte XML.
     * @return dokumen DOM hasil parse.
     */
    private fun parseXml(xml: ByteArray): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            isExpandEntityReferences = false
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(xml))
    }
}

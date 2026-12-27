package id.brankasakun

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun parseGithubReleaseSesuaiKonvensiPadu() {
        val json = JSONObject(
            """
            {
              "tag_name": "v1.2.5",
              "body": "versionCode: 10\nsha256: ${"a".repeat(64)}\nPerbaikan keamanan.",
              "assets": [
                {"name": "catatan.txt", "browser_download_url": "https://github.com/x/catatan.txt"},
                {"name": "BrankasAkun-v1.2.5.apk", "browser_download_url": "https://github.com/bg-dw/brankas-akun-releases/releases/download/v1.2.5/app.apk"}
              ]
            }
            """.trimIndent()
        )
        val update = parseGithubRelease(json)
        assertEquals(10L, update?.versionCode)
        assertEquals("1.2.5", update?.versionName)
        assertEquals("https://github.com/bg-dw/brankas-akun-releases/releases/download/v1.2.5/app.apk", update?.apkUrl)
        assertEquals("a".repeat(64), update?.sha256)
    }

    @Test
    fun parseGithubReleaseTanpaVersionCodeDitolak() {
        val json = JSONObject(
            """{"tag_name":"v1.2.5","body":"tanpa kode","assets":[
               {"name":"app.apk","browser_download_url":"https://github.com/bg-dw/brankas-akun-releases/releases/download/v1.2.5/app.apk"}]}"""
        )
        assertNull(parseGithubRelease(json))
    }

    @Test
    fun parseUpdateJsonCadangan() {
        val json = JSONObject(
            """{"versionCode":10,"versionName":"1.2.5",
               "apkUrl":"https://github.com/bg-dw/brankas-akun-releases/releases/download/v1.2.5/app.apk",
               "sha256":"${"b".repeat(64)}","changelog":"Baru"}"""
        )
        val update = parseUpdateJson(json)
        assertEquals(10L, update?.versionCode)
        assertEquals("1.2.5", update?.versionName)
        assertEquals("b".repeat(64), update?.sha256)
        assertNull(parseUpdateJson(JSONObject("""{"versionCode":0}""")))
    }

    /** Tanpa sha256 update ditolak, dari kedua sumber. */
    @Test
    fun tanpaSha256Ditolak() {
        val github = JSONObject(
            """{"tag_name":"v1.2.5","body":"versionCode: 10",
               "assets":[{"name":"app.apk",
               "browser_download_url":"https://github.com/x/app.apk"}]}"""
        )
        assertNull(parseGithubRelease(github))
        val cadangan = JSONObject(
            """{"versionCode":10,"versionName":"1.2.5",
               "apkUrl":"https://github.com/x/app.apk"}"""
        )
        assertNull(parseUpdateJson(cadangan))
    }

    /** Host unduhan di luar GitHub ditolak walau sha256 ada. */
    @Test
    fun hostAsingDitolak() {
        val json = JSONObject(
            """{"versionCode":10,"versionName":"1.2.5",
               "apkUrl":"https://example.com/app.apk",
               "sha256":"${"c".repeat(64)}"}"""
        )
        assertNull(parseUpdateJson(json))
    }
}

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
                {"name": "catatan.txt", "browser_download_url": "https://example.invalid/catatan.txt"},
                {"name": "BrankasAkun-v1.2.5.apk", "browser_download_url": "https://example.invalid/app.apk"}
              ]
            }
            """.trimIndent()
        )
        val update = parseGithubRelease(json)
        assertEquals(10L, update?.versionCode)
        assertEquals("1.2.5", update?.versionName)
        assertEquals("https://example.invalid/app.apk", update?.apkUrl)
        assertEquals("a".repeat(64), update?.sha256)
    }

    @Test
    fun parseGithubReleaseTanpaVersionCodeDitolak() {
        val json = JSONObject(
            """{"tag_name":"v1.2.5","body":"tanpa kode","assets":[
               {"name":"app.apk","browser_download_url":"https://example.invalid/app.apk"}]}"""
        )
        assertNull(parseGithubRelease(json))
    }

    @Test
    fun parseUpdateJsonCadangan() {
        val json = JSONObject(
            """{"versionCode":10,"versionName":"1.2.5",
               "apkUrl":"https://example.invalid/app.apk","changelog":"Baru"}"""
        )
        val update = parseUpdateJson(json)
        assertEquals(10L, update?.versionCode)
        assertEquals("1.2.5", update?.versionName)
        assertNull(update?.sha256)
        assertNull(parseUpdateJson(JSONObject("""{"versionCode":0}""")))
    }
}

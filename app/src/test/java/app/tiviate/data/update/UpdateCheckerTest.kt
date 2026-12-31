package app.tiviate.data.update

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class UpdateCheckerTest {

    @Test
    fun versionsCompareNumerically() {
        assertTrue(UpdateChecker.isNewer("v0.2.0", "0.1.0"))
        assertTrue(UpdateChecker.isNewer("0.10.0", "0.9.3"))
        assertTrue(UpdateChecker.isNewer("1.0", "0.9.9"))
        assertFalse(UpdateChecker.isNewer("v0.1.0", "0.1.0"))
        assertFalse(UpdateChecker.isNewer("0.1.0", "0.2.0"))
        assertFalse("pre-release tags are not offered", UpdateChecker.isNewer("0.3.0-beta1", "0.2.0"))
        assertFalse(UpdateChecker.isNewer("nonsense", "0.1.0"))
    }

    @Test
    fun readsTheApkFromTheLatestRelease() {
        val json = """
            {"tag_name":"v0.2.0","name":"Tiviate 0.2.0","body":"What's new\n- Backup","draft":false,"prerelease":false,
             "assets":[{"name":"notes.txt","browser_download_url":"https://x/notes.txt","size":10},
                       {"name":"Tiviate-0.2.0.apk","browser_download_url":"https://x/Tiviate-0.2.0.apk","size":9500000}]}
        """.trimIndent()
        val r = UpdateChecker.parseLatest(json)!!
        assertEquals("0.2.0", r.version)
        assertEquals("https://x/Tiviate-0.2.0.apk", r.apkUrl)
        assertEquals(9_500_000L, r.apkSize)
        assertEquals("What's new\n- Backup", r.notes)
    }

    @Test
    fun releasesWithoutAnApkOrDraftsAreIgnored() {
        assertNull(UpdateChecker.parseLatest("""{"tag_name":"v0.2.0","assets":[]}"""))
        assertNull(UpdateChecker.parseLatest("""{"tag_name":"v0.2.0","draft":true,"assets":[{"name":"a.apk","browser_download_url":"u","size":1}]}"""))
        assertNull(UpdateChecker.parseLatest("not json"))
    }

    @Test
    fun aDailyCheckAndLaterSkipsThatVersion() {
        val day = 24 * 3_600_000L
        assertTrue(UpdateChecker.dueForCheck(enabled = true, lastCheckAt = 0, nowMs = day))
        assertFalse(UpdateChecker.dueForCheck(enabled = true, lastCheckAt = day, nowMs = day + 3_600_000L))
        assertFalse(UpdateChecker.dueForCheck(enabled = false, lastCheckAt = 0, nowMs = day))
        assertFalse(UpdateChecker.shouldOffer("0.2.0", current = "0.1.0", skipped = "0.2.0"))
        assertTrue(UpdateChecker.shouldOffer("0.3.0", current = "0.1.0", skipped = "0.2.0"))
    }

    /** "Test builds" (a report's fix before the release): pre-releases tagged x.y.z-test.N, offered only when asked. */
    @Test
    fun testBuildsAreOfferedOnlyOnTheTestChannelAndAReleaseBeatsThem() {
        assertFalse("stable channel", UpdateChecker.isNewer("0.9.0-test.1", "0.8.9"))
        assertTrue(UpdateChecker.isNewer("0.9.0-test.1", "0.8.9", testBuilds = true))
        assertTrue(UpdateChecker.isNewer("0.9.0-test.2", "0.9.0-test.1", testBuilds = true))
        assertFalse(UpdateChecker.isNewer("0.9.0-test.1", "0.9.0-test.2", testBuilds = true))
        assertTrue("the release beats its test builds", UpdateChecker.isNewer("0.9.0", "0.9.0-test.2"))
        assertFalse("a test build isn't newer than its release", UpdateChecker.isNewer("0.9.0-test.3", "0.9.0", testBuilds = true))
        assertFalse(UpdateChecker.isNewer("0.9.0-beta", "0.8.9", testBuilds = true))
        val list = """[
            {"tag_name":"v0.9.0-test.1","draft":false,"prerelease":true,"body":"Test","assets":[{"name":"Tiviate.apk","browser_download_url":"https://x/t.apk","size":5}]},
            {"tag_name":"v0.8.9","draft":false,"prerelease":false,"body":"Rel","assets":[{"name":"Tiviate.apk","browser_download_url":"https://x/r.apk","size":6}]}
        ]"""
        assertEquals("0.9.0-test.1", UpdateChecker.parseNewest(list, testBuilds = true)!!.version)
        assertEquals("0.8.9", UpdateChecker.parseNewest(list, testBuilds = false)!!.version)
    }

    @Test
    fun theReleasePageNamesTheVersion() {
        val r = UpdateChecker.fromPage("https://github.com/Amitk2108/tiviate/releases/tag/v1.6.2")!!
        assertEquals("1.6.2", r.version)
        assertEquals("https://github.com/Amitk2108/tiviate/releases/download/v1.6.2/Tiviate.apk", r.apkUrl)
        assertNull("no release yet", UpdateChecker.fromPage("https://github.com/Amitk2108/tiviate/releases"))
        assertNull("a Wi-Fi sign-in page", UpdateChecker.fromPage("https://hotel.example/login?to=/releases/latest"))
    }

    @Test
    fun aBrokenDownloadGoesOnWhereItStopped() {
        val apk = ByteArray(300_000) { (it % 251).toByte() }
        val file = File.createTempFile("update", ".apk")
        val server = MockWebServer()
        try {
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                var calls = 0
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    if (calls++ == 0) return MockResponse().setBody(Buffer().write(apk)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                    val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                    val rest = apk.copyOfRange(from, apk.size)
                    return MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(Buffer().write(rest))
                }
            }
            server.start()
            val progress = mutableListOf<Int>()
            runBlocking { UpdateChecker.fetch(OkHttpClient(), Release("9.9.9", server.url("/a.apk").toString(), apk.size.toLong(), ""), file) { progress += it } }
            assertArrayEquals(apk, file.readBytes())
            assertEquals(100, progress.last())
            assertEquals("never back to 0", progress.sorted(), progress)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
            file.delete()
        }
    }

    /** Reports 576, 577: back from allowing installs, or a download left halfway: what is there already isn't fetched again. */
    @Test
    fun whatIsThereIsNotDownloadedAgain() {
        val apk = ByteArray(50_000) { (it % 251).toByte() }
        val file = File.createTempFile("update", ".apk")
        val server = MockWebServer()
        try {
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                    if (from >= apk.size) return MockResponse().setResponseCode(416)
                    return MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(Buffer().write(apk.copyOfRange(from, apk.size)))
                }
            }
            server.start()
            fun get(size: Long) = runBlocking { UpdateChecker.fetch(OkHttpClient(), Release("9.9.9", server.url("/a.apk").toString(), size, ""), file) { } }
            file.writeBytes(apk.copyOf(20_000))
            get(50_000)
            assertArrayEquals("the rest of it", apk, file.readBytes())
            assertEquals("bytes=20000-", server.takeRequest().getHeader("Range"))
            get(50_000)
            assertEquals("all there: not asked", 1, server.requestCount)
            file.writeBytes(ByteArray(60_000))
            get(0) // another file, its size not known: from the start
            assertArrayEquals(apk, file.readBytes())
        } finally {
            server.shutdown()
            file.delete()
        }
    }

    @Test
    fun releaseNotesShowAsPlainText() {
        val md = "Made by **Amit** ([@Amitk2108](https://github.com/Amitk2108)).\n\n> **Player only.** No channels.\n\n## Install\n- `adb install`"
        assertEquals("Made by Amit (@Amitk2108).\n\nPlayer only. No channels.\n\nInstall\n- adb install", app.tiviate.ui.components.plainNotes(md))
    }
}

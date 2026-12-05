package app.tiviate.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/** Owner (4 Dec 2026): "Send a report to the developer" posts the report to the relay (report-relay/), which files it. */
@RunWith(AndroidJUnit4::class)
class ReportsTest {
    private val server = MockWebServer().apply { start() }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun aReportIsPostedWithoutLoginsAndItsNumberComesBack() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"number":42}"""))
        val number = Reports.post(
            OkHttpClient(), server.url("/").toString().trimEnd('/'), kind = "report",
            note = "Archive on http://me:secret@prov.tv/live/me/secret/1.ts stays live", log = "Player: Playing index.m3u8",
            version = "0.7.7", android = "12", device = "Philips 65OLED935",
        )
        assertEquals(42, number)
        val request = server.takeRequest()
        assertEquals("/report", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("report", body.getString("kind"))
        assertEquals("0.7.7", body.getString("version"))
        assertEquals("Philips 65OLED935", body.getString("device"))
        assertTrue(body.getString("log").contains("Playing index.m3u8"))
        assertFalse("no login in the note: ${body.getString("note")}", body.getString("note").contains("secret"))
    }

    /** Owner (5 Dec 2026): problems Tiviate notices go by themselves (when turned on), at most one a day per device. */
    @Test
    fun anAutomaticProblemReportGoesAtMostOnceADay() {
        val dir = java.nio.file.Files.createTempDirectory("reports").toFile()
        try {
            val day = 86_400_000L
            assertTrue("the first one goes", Reports.problemDue(dir, nowMs = 10 * day))
            Reports.problemSent(dir, nowMs = 10 * day)
            assertFalse("not again the same day", Reports.problemDue(dir, nowMs = 10 * day + day / 2))
            assertTrue("the next day it may", Reports.problemDue(dir, nowMs = 11 * day + 1))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aRelayThatSaysNoIsAnError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"too many reports, try again in a minute"}"""))
        try {
            Reports.post(OkHttpClient(), server.url("/").toString().trimEnd('/'), "crash", "", "log", "0.7.7", "12", "TV")
            fail("expected an error")
        } catch (e: java.io.IOException) {
            assertTrue(e.message, e.message!!.contains("too many reports"))
        }
    }
}

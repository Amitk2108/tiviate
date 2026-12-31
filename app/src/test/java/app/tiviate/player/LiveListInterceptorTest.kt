package app.tiviate.player

import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #238: a channel's link leads to a list whose address stops working (or growing) after five minutes. */
@RunWith(AndroidJUnit4::class)
class LiveListInterceptorTest {
    private var nowMs = 0L
    private var session = 0
    private var live = 100
    /** What an old session's address answers: null is the list as it was at the end, else that HTTP code. */
    private var oldSays: Int? = null
    private var linkWorks = true
    private val asked = ArrayList<String>()
    private var two: () -> MockResponse = { MockResponse().setResponseCode(404) }
    private val atEnd = HashMap<Int, Int>()

    private fun list(sequence: Int) = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:$sequence\n" + (0..2).joinToString("") { "#EXTINF:6,\nseg${sequence + it}.ts?t=${asked.size}\n" }

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                asked += path
                return when {
                    path == "/channel" && !linkWorks -> MockResponse().setResponseCode(503)
                    path == "/channel" -> { atEnd[session] = live; session++; MockResponse().setResponseCode(302).setHeader("Location", "/s$session/list.m3u8") }
                    path == "/two.m3u8" -> two()
                    path == "/film" -> MockResponse().setResponseCode(302).setHeader("Location", "/film.mp4")
                    path == "/film.mp4" -> MockResponse().setBody("not a list")
                    path == "/s$session/list.m3u8" -> MockResponse().setBody(list(live))
                    path.startsWith("/s") -> oldSays?.let { MockResponse().setResponseCode(it) } ?: MockResponse().setBody(list(atEnd.getValue(path.drop(2).substringBefore('/').toInt())))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        start()
    }
    private val client = OkHttpClient.Builder().addInterceptor(LiveListInterceptor { nowMs }).build()

    @After
    fun tearDown() = server.shutdown()

    /** The answer's code, its address and the first segment's number. */
    private fun get(path: String): Triple<Int, String, Int?> = client.newCall(Request.Builder().url(server.url(path)).build()).execute().use {
        Triple(it.code, it.request.url.encodedPath, Regex("SEQUENCE:(\\d+)").find(it.body.string())?.groupValues?.get(1)?.toInt())
    }

    /** One refresh, [ms] after the last, with one more segment on the air. */
    private fun refresh(ms: Long = 6_000, grown: Int = 1): Triple<Int, String, Int?> { nowMs += ms; live += grown; return get("/s1/list.m3u8") }

    @Test
    fun aListThatGrowsIsLeftAlone() {
        get("/channel")
        repeat(60) { assertEquals(Triple(200, "/s1/list.m3u8", 101 + it), refresh()) }
        assertEquals("the link itself was asked once", 1, asked.count { it == "/channel" })
        assertEquals("one request for each refresh", 62, asked.size)
    }

    @Test
    fun aRefusedListGoesOnFromTheChannelsLink() {
        oldSays = 403
        get("/channel")
        refresh()
        atEnd[session] = live; session = 7 // the address given at the start has run out
        assertEquals(Triple(200, "/s8/list.m3u8", 102), refresh())
        val soFar = asked.size
        assertEquals("the new address from now on", Triple(200, "/s8/list.m3u8", 103), refresh())
        assertEquals(soFar + 1, asked.size)
    }

    @Test
    fun aListThatStopsGrowingGoesOnFromTheChannelsLink() {
        get("/channel")
        refresh()
        atEnd[1] = live; session = 7
        assertEquals("a short wait is no reason", 101, refresh(3_000, 0).third)
        assertEquals(101, refresh(3_000).third)
        assertEquals("two segments without anything new", Triple(200, "/s8/list.m3u8", 103), refresh(6_000))
    }

    @Test
    fun whenTheLinkDoesntHelpEitherThePlayerSeesTheFirstAnswer() {
        oldSays = 403
        get("/channel")
        refresh()
        session = 7; linkWorks = false
        assertEquals(403, refresh().first)
        assertEquals(403, refresh(1_000).first)
        assertEquals("not asked again at once", 2, asked.count { it == "/channel" })
        linkWorks = true
        assertEquals(200, refresh().first)
    }

    /** Reports 662, 710: Media3 goes by the numbers alone, so another server's are changed to the first one's. */
    @Test
    fun anotherServersNumbersAreKeptToTheFirstOnes() {
        val answers = ArrayDeque(
            listOf(
                "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:50\n#EXTINF:6,\na.ts\n#EXTINF:6,\nb.ts\n",
                "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:91\n#EXTINF:6,\nb.ts\n#EXTINF:6,\nc.ts\n",
                "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:52\n#EXTINF:6,\nc.ts\n#EXTINF:6,\nd.ts\n",
                "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:12\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:6,\nd.ts\n#EXTINF:6,\ne.ts\n",
            ),
        )
        two = { MockResponse().setBody(answers.removeFirst()) }
        assertEquals(50, get("/two.m3u8").third)
        assertEquals(51, get("/two.m3u8").third)
        assertEquals(52, get("/two.m3u8").third)
        assertEquals("a key can depend on the number: left alone", 12, get("/two.m3u8").third)
    }

    /** Report 661: one server's list has a clock, the other's doesn't; a list that had one from the start keeps it. */
    @Test
    fun aClockOnlyALaterListHasIsLeftOut() {
        fun list(n: Int, clock: Boolean) = "#EXTM3U\r\n#EXT-X-MEDIA-SEQUENCE:$n\r\n" + (if (clock) "#EXT-X-PROGRAM-DATE-TIME:2026-12-26T23:59:00Z\r\n" else "") + "#EXTINF:6,\r\np$n.ts\r\n#EXTINF:6,\r\np${n + 1}.ts\r\n"
        fun lists(client: OkHttpClient, vararg answers: String): List<String> = answers.map { a ->
            two = { MockResponse().setBody(a) }
            client.newCall(Request.Builder().url(server.url("/two.m3u8")).build()).execute().use { it.body.string() }
        }
        assertEquals(listOf(list(1, false), list(2, false), list(3, false)), lists(client, list(1, false), list(2, true), list(3, false)))
        val other = OkHttpClient.Builder().addInterceptor(LiveListInterceptor { nowMs }).build()
        assertEquals(listOf(list(1, true), list(2, true)), lists(other, list(1, true), list(2, true)))
    }

    @Test
    fun otherRedirectsPassThrough() {
        assertEquals(Triple(200, "/film.mp4", null), get("/film"))
        nowMs += 60_000
        assertEquals(Triple(200, "/film.mp4", null), get("/film.mp4"))
        assertTrue(asked.toString(), asked == listOf("/film", "/film.mp4", "/film.mp4"))
    }
}

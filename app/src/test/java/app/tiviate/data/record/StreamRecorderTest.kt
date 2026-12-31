package app.tiviate.data.record

import app.tiviate.data.stalker.StalkerLinks
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StreamRecorderTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val routes = HashMap<String, (RecordedRequest) -> MockResponse>()
    private var now = 0L
    private val recorder = StreamRecorder(OkHttpClient(), clock = { now }, pause = { now += it })

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                routes[request.requestUrl?.encodedPath.orEmpty()]?.invoke(request) ?: MockResponse().setResponseCode(404)
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun body(text: String, type: String = "application/octet-stream") = MockResponse().setBody(text).setHeader("Content-Type", type)

    private fun record(path: String, untilMs: Long, fromMs: Long = now): Pair<String, String> {
        val out = ByteArrayOutputStream()
        var ext = ""
        runBlocking { recorder.record(server.url(path).toString(), "Tiviate-test", emptyMap(), untilMs, open = { e -> ext = e; out }, openMaster = ::newMaster, fromMs = fromMs) }
        return ext to out.toString(Charsets.UTF_8)
    }

    /** Report 594: a Stalker channel's link is only its name; every connection asks the portal for a real one. */
    @Test
    fun aStalkerChannelIsRecordedFromThePortalsLinks() {
        var asked = 0
        StalkerLinks.resolve = { link -> assertEquals("stalker://3/live?cmd=x", link); server.url("/real/${++asked}.ts").toString() }
        try {
            routes["/real/1.ts"] = { body("ONE") }
            routes["/real/2.ts"] = { now = 10_000; body("TWO") }
            val out = ByteArrayOutputStream()
            runBlocking { recorder.record("stalker://3/live?cmd=x", "MAG", emptyMap(), 9_000, open = { out }, openMaster = ::newMaster) }
            assertEquals("ONE", out.toString(Charsets.UTF_8).take(3))
            assertEquals(2, asked)
        } finally {
            StalkerLinks.resolve = { null }
        }
    }

    private fun newMaster() = File(temp.newFolder(), StreamRecorder.LIST)

    /** A recording kept as a folder: its master list's file. */
    private fun recordFolder(path: String, untilMs: Long): File {
        var master: File? = null
        runBlocking {
            recorder.record(server.url(path).toString(), "Tiviate-test", emptyMap(), untilMs, open = { error("not a single file") }, openMaster = { newMaster().also { master = it } })
        }
        return master!!
    }

    /**
     * Discussion #180: a FAT32 drive's files stop at 4 GB, so there a plain stream is kept as parts in a folder, cut
     * between 188-byte MPEG-TS packets, with a list that plays them as one recording.
     */
    @Test
    fun onAFat32DriveAPlainStreamIsKeptInParts() {
        val stream = ByteArray(188 * 5) { (it / 188).toByte() } // five packets, each its own number
        routes["/fat/1.ts"] = { MockResponse().setBody(okio.Buffer().write(stream)).setHeader("Content-Type", "video/mp2t") }
        var master: File? = null
        val inParts = StreamRecorder(OkHttpClient(), clock = { now }, pause = { now += it }, partBytes = 188L * 2)
        runBlocking {
            inParts.record(server.url("/fat/1.ts").toString(), "Tiviate-test", emptyMap(), 1_000, open = { error("not one file") }, openMaster = { newMaster().also { master = it } }, folder = true)
        }
        val root = master!!.parentFile!!
        assertEquals(listOf(376L, 376L, 188L), (0..2).map { File(root, "$it.ts").length() })
        assertEquals("the second part starts with the third packet", 2, File(root, "1.ts").readBytes().first().toInt())
        val list = master!!.readText()
        assertTrue(list, list.contains("0.ts\n") && list.contains("1.ts\n") && list.contains("2.ts\n") && list.endsWith("#EXT-X-ENDLIST\n"))
    }

    /** Discussion #180: on a FAT32 drive an HLS stream is kept segment by segment in a folder, not added to one file. */
    @Test
    fun onAFat32DriveAnHlsStreamIsKeptSegmentBySegment() {
        routes["/fh/index.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\na.ts\n#EXTINF:4,\nb.ts\n#EXT-X-ENDLIST\n") }
        routes["/fh/a.ts"] = { body("[a]") }
        routes["/fh/b.ts"] = { body("[b]") }
        var master: File? = null
        runBlocking {
            recorder.record(server.url("/fh/index.m3u8").toString(), "Tiviate-test", emptyMap(), 60_000, open = { error("not one file") }, openMaster = { newMaster().also { master = it } }, folder = true)
        }
        val root = master!!.parentFile!!
        assertEquals("[a]", File(root, "video/0.ts").readText())
        assertEquals("[b]", File(root, "video/1.ts").readText())
        assertTrue(master!!.readText(), master!!.readText().trim().endsWith("video/index.m3u8"))
    }

    @Test
    fun aPlainStreamIsReopenedWhenItDropsUntilTheEndTime() {
        routes["/live/1.ts"] = { body("TSDATA", "video/mp2t") } // each connection ends after a few bytes
        val (ext, data) = record("/live/1.ts", untilMs = 7_000)
        assertEquals("ts", ext)
        assertEquals("three connections (0 s, 3 s, 6 s)", "TSDATA".repeat(3), data)
    }

    /**
     * Report 435 (nobef): the server sends each viewer on to a session address, and the lists' links are relative to that
     * one. Resolved against the address asked for, every list and segment was missed and the recording ended at once.
     */
    /** Report 533: the server closed the first connection without an answer (an account's connection not free yet). */
    @Test
    fun aFirstConnectionThatIsDroppedIsTriedAgain() {
        var asked = 0
        routes["/live"] = { if (asked++ < 2) MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) else body("LIVE") }
        assertTrue(record("/live", untilMs = now + 10_000).second.startsWith("LIVE"))
    }

    @Test
    fun theLogsReasonNamesNoLinkServerOrFile() {
        assertEquals("unexpected end of stream on •", Recordings.reasonForLog("unexpected end of stream on http://tv.example.com:8080/..."))
        assertEquals("•: open failed: EROFS (Read-only file system)", Recordings.reasonForLog("/storage/1A2B/Movies/Star Sport 1.ts: open failed: EROFS (Read-only file system)"))
        assertEquals("Failed to connect to •", Recordings.reasonForLog("Failed to connect to 10.0.0.1:80"))
        assertEquals("HTTP 403", Recordings.reasonForLog("HTTP 403"))
    }

    @Test
    fun hlsBehindARedirectResolvesItsLinksWhereTheListCameFrom() {
        routes["/tve/index.m3u8"] = { MockResponse().setResponseCode(302).setHeader("Location", "/s1/tve/index.m3u8") }
        routes["/s1/tve/index.m3u8"] = { body("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nv1/index.m3u8\n") }
        // The media list asked for by its own address goes to another session address again.
        routes["/s1/tve/v1/index.m3u8"] = { MockResponse().setResponseCode(302).setHeader("Location", "/s2/tve/v1/index.m3u8") }
        routes["/s2/tve/v1/index.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:4,\nseg1.ts\n#EXTINF:4,\nseg2.ts\n#EXT-X-ENDLIST\n") }
        listOf(1, 2).forEach { n -> routes["/s2/tve/v1/seg$n.ts"] = { body("[$n]") } }
        val (ext, data) = record("/tve/index.m3u8", untilMs = 60_000)
        assertEquals("ts", ext)
        assertEquals("[1][2]", data)
    }

    /** Report 435: the same with the sound in a list of its own (kept as a folder). */
    @Test
    fun aFolderBehindARedirectResolvesEachListWhereItCameFrom() {
        routes["/tve/index.m3u8"] = { MockResponse().setResponseCode(302).setHeader("Location", "/s1/tve/index.m3u8") }
        routes["/s1/tve/index.m3u8"] = {
            body("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",DEFAULT=YES,URI=\"a1/index.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\"\nv1/index.m3u8\n")
        }
        val list = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:4,\nseg1.ts\n#EXT-X-ENDLIST\n"
        listOf("v1", "a1").forEach { t ->
            routes["/s1/tve/$t/index.m3u8"] = { MockResponse().setResponseCode(302).setHeader("Location", "/s2/tve/$t/index.m3u8") }
            routes["/s2/tve/$t/index.m3u8"] = { body(list) }
            routes["/s2/tve/$t/seg1.ts"] = { body("[$t]") }
        }
        val master = recordFolder("/tve/index.m3u8", untilMs = 60_000)
        assertEquals("[v1]", File(master.parentFile, "video/0.ts").readText())
        assertEquals("[a1]", File(master.parentFile, "audio0/0.ts").readText())
    }

    @Test
    fun hlsFollowsTheBestVariantAndAppendsSegmentsOnce() {
        routes["/hls/master.m3u8"] = {
            body("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200000\nlow/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nhigh/index.m3u8\n")
        }
        var refresh = 0
        routes["/hls/high/index.m3u8"] = {
            refresh++
            // A live window that moves on by one segment, then ends.
            if (refresh == 1) body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:10\n#EXTINF:4,\ns10.ts\n#EXTINF:4,\ns11.ts\n")
            else body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:11\n#EXTINF:4,\ns11.ts\n#EXTINF:4,\ns12.ts\n#EXT-X-ENDLIST\n")
        }
        listOf(10, 11, 12).forEach { n -> routes["/hls/high/s$n.ts"] = { body("[$n]") } }
        val (ext, data) = record("/hls/master.m3u8", untilMs = 60_000)
        assertEquals("ts", ext)
        assertEquals("[10][11][12]", data)
    }

    @Test
    fun fmp4SegmentsStartWithTheirInitSection() {
        routes["/v/index.m3u8"] = { body("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\na.m4s\n#EXT-X-ENDLIST\n") }
        routes["/v/init.mp4"] = { body("<init>") }
        routes["/v/a.m4s"] = { body("<a>") }
        val (ext, data) = record("/v/index.m3u8", untilMs = 60_000)
        assertEquals("mp4", ext)
        assertEquals("<init><a>", data)
    }

    @Test
    fun encryptedStreamsAreRefused() {
        routes["/e/index.m3u8"] = { body("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n") }
        val error = runCatching { record("/e/index.m3u8", untilMs = 60_000) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("encrypted"))
    }

    /** TOX3 reports (Go3 Sport HD): the sound in lists of its own; the video variant alone made a silent recording. */
    @Test
    fun aStreamWhoseSoundComesSeparatelyIsKeptAsAFolderWithAMasterList() {
        // Shaped like ORF 1's list: two sound lists in the variant's group, subtitles, key frames.
        routes["/s/master.m3u8"] = {
            body(
                """
                #EXTM3U
                #EXT-X-VERSION:7
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-aacl-206",LANGUAGE="de",NAME="Deutsch",DEFAULT=YES,AUTOSELECT=YES,CHANNELS="2",URI="orf1-audio_206101_de=206000.m3u8"
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-aacl-206",LANGUAGE="mul",NAME="Multiple languages",AUTOSELECT=YES,CHANNELS="2",URI="orf1-audio_206104_mul=206000.m3u8"
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="other",LANGUAGE="en",NAME="English",URI="other.m3u8"
                #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="textstream",LANGUAGE="de",NAME="Deutsch",AUTOSELECT=YES,URI="orf1-textstream_1270351735_deu=8000.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=815000,CODECS="mp4a.40.2,avc1.4D401E",RESOLUTION=512x288,AUDIO="audio-aacl-206",SUBTITLES="textstream",CLOSED-CAPTIONS=NONE
                orf1-video=496400.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=6415000,CODECS="mp4a.40.2,avc1.640020",RESOLUTION=1280x720,FRAME-RATE=50,AUDIO="audio-aacl-206",SUBTITLES="textstream",CLOSED-CAPTIONS=NONE
                orf1-video=5299600.m3u8
                #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=773000,CODECS="avc1.640020",RESOLUTION=1280x720,URI="keyframes/orf1-video=5299600.m3u8"
                """.trimIndent(),
            )
        }
        routes["/s/orf1-video=5299600.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MAP:URI=\"v-init.mp4\"\n#EXTINF:4,\nv1.m4s\n#EXTINF:4,\nv2.m4s\n#EXT-X-ENDLIST\n") }
        routes["/s/v-init.mp4"] = { body("<vi>") }
        routes["/s/v1.m4s"] = { body("<v1>") }
        routes["/s/v2.m4s"] = { body("<v2>") }
        routes["/s/orf1-audio_206101_de=206000.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nde1.aac\n#EXTINF:4,\nde2.aac\n#EXT-X-ENDLIST\n") }
        routes["/s/orf1-audio_206104_mul=206000.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:8,\nmul.aac\n#EXT-X-ENDLIST\n") }
        listOf("de1", "de2", "mul").forEach { n -> routes["/s/$n.aac"] = { body("<$n>") } }
        routes["/s/orf1-textstream_1270351735_deu=8000.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nt1.webvtt\n#EXTINF:4,\nt2.webvtt\n#EXT-X-ENDLIST\n") }
        listOf("t1", "t2").forEach { n -> routes["/s/$n.webvtt"] = { body("WEBVTT <$n>") } }

        val master = recordFolder("/s/master.m3u8", untilMs = 60_000)
        val root = master.parentFile!!

        assertEquals(
            listOf(
                "#EXTM3U",
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",LANGUAGE=\"de\",NAME=\"Deutsch\",DEFAULT=YES,AUTOSELECT=YES,CHANNELS=\"2\",URI=\"audio0/index.m3u8\"",
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",LANGUAGE=\"mul\",NAME=\"Multiple languages\",AUTOSELECT=YES,CHANNELS=\"2\",URI=\"audio1/index.m3u8\"",
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subtitles\",LANGUAGE=\"de\",NAME=\"Deutsch\",AUTOSELECT=YES,URI=\"subtitles0/index.m3u8\"",
                "#EXT-X-STREAM-INF:BANDWIDTH=6415000,CODECS=\"mp4a.40.2,avc1.640020\",RESOLUTION=1280x720,FRAME-RATE=50,AUDIO=\"audio\",SUBTITLES=\"subtitles\",CLOSED-CAPTIONS=NONE",
                "video/index.m3u8",
            ),
            master.readLines(),
        )
        val video = File(root, "video/index.m3u8").readText()
        assertTrue(video, video.contains("#EXT-X-MAP:URI=\"init.mp4\"") && video.contains("0.m4s\n") && video.contains("1.m4s\n") && video.endsWith("#EXT-X-ENDLIST\n"))
        assertEquals("<vi>", File(root, "video/init.mp4").readText())
        assertEquals("<v2>", File(root, "video/1.m4s").readText())
        assertEquals("<de2>", File(root, "audio0/1.aac").readText())
        assertEquals("<mul>", File(root, "audio1/0.aac").readText())
        assertTrue(File(root, "audio1/index.m3u8").readText().endsWith("#EXTINF:8.000,\n0.aac\n#EXT-X-ENDLIST\n"))
        assertEquals("WEBVTT <t2>", File(root, "subtitles0/1.webvtt").readText())
        assertTrue(File(root, "subtitles0/index.m3u8").readText().endsWith("0.webvtt\n#EXTINF:4.000,\n1.webvtt\n#EXT-X-ENDLIST\n"))
    }

    /** Review of #178: subtitles are extra. A subtitle list that doesn't load is left out; picture and sound record as before. */
    @Test
    fun aSubtitleListThatDoesntLoadIsLeftOut() {
        routes["/u/master.m3u8"] = {
            body(
                "#EXTM3U\n" +
                    "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",LANGUAGE=\"de\",NAME=\"Deutsch\",URI=\"de.m3u8\"\n" +
                    "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",LANGUAGE=\"de\",NAME=\"Deutsch\",URI=\"gone.m3u8\"\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\",SUBTITLES=\"s\"\nvideo.m3u8\n",
            )
        }
        routes["/u/video.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nv.ts\n#EXT-X-ENDLIST\n") }
        routes["/u/v.ts"] = { body("[v]") }
        routes["/u/de.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\na.aac\n#EXT-X-ENDLIST\n") }
        routes["/u/a.aac"] = { body("[a]") }
        // gone.m3u8 has no route: the server answers 404.

        val master = recordFolder("/u/master.m3u8", untilMs = 60_000)
        val root = master.parentFile!!

        assertEquals("[v]", File(root, "video/0.ts").readText())
        assertEquals("[a]", File(root, "audio0/0.aac").readText())
        assertTrue("no subtitles in the master list", master.readLines().none { "SUBTITLES" in it })
        assertTrue(master.readLines().any { it.startsWith("#EXT-X-STREAM-INF") && "AUDIO=\"audio\"" in it })
    }

    @Test
    fun subtitleListsAloneKeepTheRecordingAsAFolderWithNumberedSubtitles() {
        routes["/t/master.m3u8"] = {
            body(
                "#EXTM3U\n" +
                    "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",LANGUAGE=\"de\",NAME=\"Deutsch\",URI=\"de.m3u8\"\n" +
                    "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",LANGUAGE=\"en\",NAME=\"English\",URI=\"en.m3u8\"\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=900000,SUBTITLES=\"s\"\nvideo.m3u8\n",
            )
        }
        routes["/t/video.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nv.ts\n#EXT-X-ENDLIST\n") }
        routes["/t/v.ts"] = { body("[v]") }
        listOf("de", "en").forEach { l ->
            routes["/t/$l.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\n$l-seg?n=1\n#EXT-X-ENDLIST\n") }
            routes["/t/$l-seg"] = { body("WEBVTT $l") }
        }

        val master = recordFolder("/t/master.m3u8", untilMs = 60_000)
        val root = master.parentFile!!

        assertEquals(
            listOf(
                "#EXTM3U",
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subtitles\",LANGUAGE=\"de\",NAME=\"Deutsch\",URI=\"subtitles0/index.m3u8\"",
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subtitles\",LANGUAGE=\"en\",NAME=\"English\",URI=\"subtitles1/index.m3u8\"",
                "#EXT-X-STREAM-INF:BANDWIDTH=900000,SUBTITLES=\"subtitles\"",
                "video/index.m3u8",
            ),
            master.readLines(),
        )
        assertEquals("[v]", File(root, "video/0.ts").readText())
        assertEquals("WEBVTT de", File(root, "subtitles0/0.vtt").readText())
        assertEquals("WEBVTT en", File(root, "subtitles1/0.vtt").readText())
    }

    @Test
    fun liveSoundAndPictureListsStartAsFarBackAsTheShortestReaches() {
        routes["/a/master.m3u8"] = {
            body("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"sound.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\"\nvideo.m3u8\n")
        }
        var videoCalls = 0
        var soundCalls = 0
        // 12 s of picture, but only 8 s of sound: the first picture segment is older than any sound.
        routes["/a/video.m3u8"] = {
            val end = if (++videoCalls == 1) "" else "#EXT-X-ENDLIST\n"
            body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:4,\nv1.ts\n#EXTINF:4,\nv2.ts\n#EXTINF:4,\nv3.ts\n$end")
        }
        routes["/a/sound.m3u8"] = {
            val end = if (++soundCalls == 1) "" else "#EXT-X-ENDLIST\n"
            body("#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:2,\na7.ts\n#EXTINF:2,\na8.ts\n#EXTINF:2,\na9.ts\n#EXTINF:2,\na10.ts\n$end")
        }
        listOf("v1", "v2", "v3", "a7", "a8", "a9", "a10").forEach { n -> routes["/a/$n.ts"] = { body("<$n>") } }

        val root = recordFolder("/a/master.m3u8", untilMs = 60_000).parentFile!!

        assertEquals(listOf("<v2>", "<v3>"), listOf("0", "1").map { File(root, "video/$it.ts").readText() })
        assertTrue("no older picture", !File(root, "video/2.ts").exists())
        assertEquals(listOf("<a7>", "<a8>", "<a9>", "<a10>"), (0..3).map { File(root, "audio0/$it.ts").readText() })
    }

    @Test
    fun aVariantWithoutASoundGroupIsRecordedAsOneFile() {
        routes["/n/master.m3u8"] = {
            body("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"lt.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nvideo.m3u8\n")
        }
        routes["/n/video.m3u8"] = { body("#EXTM3U\n#EXTINF:4,\nv.ts\n#EXT-X-ENDLIST\n") }
        routes["/n/v.ts"] = { body("[v]") }
        assertEquals("ts" to "[v]", record("/n/master.m3u8", untilMs = 60_000))
    }

    @Test
    fun separateSoundIsToldFromSoundInTheVariantAndFromSubtitleLists() {
        assertTrue(Hls.separateAudio("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"lt.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nv.m3u8\n"))
        // No URI: the language is in the variant's own segments.
        org.junit.Assert.assertFalse(Hls.separateAudio("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Main\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nv.m3u8\n"))
        org.junit.Assert.assertFalse(Hls.separateAudio("#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",URI=\"en.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,SUBTITLES=\"s\"\nv.m3u8\n"))
    }

    /** A live list that keeps two hours for rewinding: 1800 segments of 4 s, s0 the oldest. Each segment holds its own name. */
    private fun rewindList(dir: String, type: String = "ts", seconds: String = "4", tags: String = "", count: Int = 1800, end: String = "") {
        routes["$dir/index.m3u8"] = {
            body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n$tags" + (0 until count).joinToString("") { "#EXTINF:$seconds,\ns$it.$type\n" } + end)
        }
        for (i in 0 until count) routes["$dir/s$i.$type"] = { body("[$i]") }
    }

    /** Issue #185: a channel with two hours of rewind was recorded from two hours ago. */
    @Test
    fun aRecordingStartedNowBeginsNearTheLiveEdgeOfALongRewindWindow() {
        now = 10_000_000
        rewindList("/w")
        assertEquals("three segments back", "[1797][1798][1799]", record("/w/index.m3u8", untilMs = now + 1_000).second)
        rewindList("/h", tags = "#EXT-X-SERVER-CONTROL:PART-HOLD-BACK=1.0,HOLD-BACK=20.0\n")
        assertEquals("the list's own hold-back", "[1795][1796][1797][1798][1799]", record("/h/index.m3u8", untilMs = now + 1_000).second)
        assertEquals("a start still to come (recorded early)", "[1797][1798][1799]", record("/w/index.m3u8", untilMs = now + 1_000, fromMs = now + 300_000).second)
    }

    /** The box was off when the programme began: what the channel still holds of it is kept. */
    @Test
    fun aRecordingThatBeginsLateTakesWhatTheRewindWindowHoldsFromItsStart() {
        now = 10_000_000
        rewindList("/w")
        val late = record("/w/index.m3u8", untilMs = now + 1_000, fromMs = now - 60_000).second
        assertEquals("a minute of 4 s segments", (1785..1799).joinToString("") { "[$it]" }, late)
        rewindList("/short", count = 5)
        assertEquals("a window that reaches less far is taken whole", "[0][1][2][3][4]", record("/short/index.m3u8", untilMs = now + 1_000, fromMs = now - 60_000).second)
    }

    @Test
    fun afterItsStartALiveRecordingKeepsEveryNewSegment() {
        now = 10_000_000
        var calls = 0
        // The list doesn't load for a while: then it has moved on by ten segments, more than a start reaches back.
        routes["/r/index.m3u8"] = {
            when (++calls) {
                1 -> body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n" + (0 until 100).joinToString("") { "#EXTINF:4,\ns$it.ts\n" })
                2, 3 -> MockResponse().setResponseCode(503)
                else -> body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:10\n" + (10 until 110).joinToString("") { "#EXTINF:4,\ns$it.ts\n" } + "#EXT-X-ENDLIST\n")
            }
        }
        for (i in 0 until 110) routes["/r/s$i.ts"] = { body("[$i]") }
        assertEquals((97 until 110).joinToString("") { "[$it]" }, record("/r/index.m3u8", untilMs = now + 60_000).second)
    }

    @Test
    fun anEmptyListIsWaitedForAndAFinishedOneIsKeptWhole() {
        now = 10_000_000
        rewindList("/f", count = 10, end = "#EXT-X-ENDLIST\n")
        assertEquals((0 until 10).joinToString("") { "[$it]" }, record("/f/index.m3u8", untilMs = now + 1_000).second)
        rewindList("/w")
        val full = routes.getValue("/w/index.m3u8")
        var calls = 0
        routes["/w/index.m3u8"] = { r -> if (++calls == 1) body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n") else full(r) }
        assertEquals("[1797][1798][1799]", record("/w/index.m3u8", untilMs = now + 2_500).second)
    }

    /** A download keeps everything its list has, also when the server leaves out the end mark. */
    @Test
    fun aDownloadIsTakenFromItsFirstSegment() {
        now = 10_000_000
        var calls = 0
        val rows = (0 until 10).joinToString("") { "#EXTINF:4,\ns$it.ts\n" }
        routes["/d/index.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n$rows" + if (++calls == 1) "" else "#EXT-X-ENDLIST\n") }
        for (i in 0 until 10) routes["/d/s$i.ts"] = { body("[$i]") }
        assertEquals((0 until 10).joinToString("") { "[$it]" }, download("/d/index.m3u8").second)
    }

    /** Issue #185, in a folder. Sound is cut a little shorter or longer than the picture, and must start at the same place. */
    @Test
    fun aRecordingKeptAsAFolderBeginsNearTheLiveEdgeWithItsSound() {
        now = 10_000_000
        routes["/m/master.m3u8"] = {
            body("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"sound/index.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\"\nvideo/index.m3u8\n")
        }
        rewindList("/m/video")
        for (seconds in listOf("3.989", "4", "4.011")) {
            rewindList("/m/sound", type = "aac", seconds = seconds)
            val root = recordFolder("/m/master.m3u8", untilMs = now + 1_000).parentFile!!
            fun kept(dir: String) = File(root, dir).listFiles().orEmpty().filter { it.name != StreamRecorder.LIST }.map { it.readText() }.sorted()
            assertEquals("picture", listOf("[1797]", "[1798]", "[1799]"), kept("video"))
            assertEquals("sound of $seconds s segments", listOf("[1797]", "[1798]", "[1799]"), kept("audio0"))
        }
    }

    @Test
    fun playlistParsing() {
        val m = Hls.media("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:5\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nhttp://cdn/x.ts?t=1\n#EXTINF:6,\ny.ts\n", "http://h/a/list.m3u8?token=9")
        assertEquals(listOf(5L to "http://cdn/x.ts?t=1", 6L to "http://h/a/y.ts"), m.segments.map { it.sequence to it.uri })
        assertEquals(6_000L, m.targetDurationMs)
        assertEquals("http://h/a/high.m3u8", Hls.bestVariant("#EXT-X-STREAM-INF:BANDWIDTH=5\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=50\nhigh.m3u8", "http://h/a/m.m3u8"))
    }

    /** A download (0.7.4): [open] starts the file again each time it's called, as a new FileOutputStream does. */
    private fun download(path: String): Pair<String, String> {
        val out = ByteArrayOutputStream()
        var ext = ""
        runBlocking { recorder.download(server.url(path).toString(), "Tiviate-test", emptyMap(), open = { e -> ext = e; out.reset(); out }, openMaster = ::newMaster) }
        return ext to out.toString(Charsets.UTF_8)
    }

    private val film = "0123456789".repeat(1_000)

    @Test
    fun aFilmIsSavedWholeWithItsOwnExtension() {
        routes["/movie/u/p/5.mkv"] = { body(film) }
        assertEquals("mkv" to film, download("/movie/u/p/5.mkv"))
    }

    @Test
    fun aDroppedDownloadGoesOnWhereItStopped() {
        val asked = ArrayList<String?>()
        routes["/movie/u/p/6.mp4"] = { req ->
            asked += req.getHeader("Range")
            val from = req.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
            if (from == null) body(film).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            else body(film.substring(from)).setResponseCode(206).setHeader("Content-Range", "bytes $from-${film.length - 1}/${film.length}")
        }
        assertEquals("mp4" to film, download("/movie/u/p/6.mp4"))
        assertEquals(2, asked.size)
        assertTrue("the second asks for the rest", asked[1]!!.startsWith("bytes=") && asked[1] != "bytes=0-")
    }

    @Test
    fun aServerThatCannotResumeSendsItAllAgainAndTheFileStartsOver() {
        var calls = 0
        routes["/movie/u/p/7.mp4"] = { if (++calls == 1) body(film).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) else body(film) }
        assertEquals("mp4" to film, download("/movie/u/p/7.mp4"))
    }

    @Test
    fun anHlsFilmEndsWithItsLastSegment() {
        routes["/movie/u/p/8.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:4,\na.ts\n#EXTINF:4,\nb.ts\n#EXT-X-ENDLIST\n") }
        routes["/movie/u/p/a.ts"] = { body("[a]") }
        routes["/movie/u/p/b.ts"] = { body("[b]") }
        assertEquals("ts" to "[a][b]", download("/movie/u/p/8.m3u8"))
    }

    private fun follow(live: Hls.Follower, first: Long, vararg names: String): List<String> =
        live.fresh(Hls.media("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:$first\n" + names.joinToString("") { "#EXTINF:4,\n$it\n" }, "http://h/x/l.m3u8"))
            .map { (if (it.discontinuity) "|" else "") + it.uri.substringAfterLast('/') }

    /** Reports 662, 710: servers behind one address that number the same list differently. */
    @Test
    fun aLiveListIsFollowedWhateverItsServersCallItsParts() {
        val live = Hls.Follower()
        assertEquals(listOf("a.ts", "b.ts", "c.ts"), follow(live, 100, "a.ts", "b.ts", "c.ts"))
        assertEquals("ahead by 7", listOf("d.ts"), follow(live, 108, "b.ts", "c.ts", "d.ts"))
        assertEquals("the first server again, behind", emptyList<String>(), follow(live, 100, "a.ts", "b.ts", "c.ts"))
        assertEquals(listOf("e.ts?t=2"), follow(live, 102, "c.ts?t=2", "d.ts?t=2", "e.ts?t=2"))
        assertEquals("a list that never counts on", listOf("f.ts"), follow(live, 102, "d.ts", "e.ts", "f.ts"))
    }

    @Test
    fun namesUsedInTurnAndListsStartedOverAreFollowedToo() {
        val live = Hls.Follower()
        follow(live, 10, "0.ts", "1.ts", "2.ts", "3.ts")
        assertEquals(listOf("4.ts", "0.ts"), follow(live, 12, "2.ts", "3.ts", "4.ts", "0.ts"))
        assertEquals(listOf("1.ts", "2.ts"), follow(live, 14, "4.ts", "0.ts", "1.ts", "2.ts"))
        assertEquals("a restarted encoder: on after a break", listOf("|n0.ts", "n1.ts"), follow(live, 0, "n0.ts", "n1.ts"))
        assertEquals(listOf("n2.ts"), follow(live, 1, "n1.ts", "n2.ts"))
        val one = Hls.Follower()
        assertEquals(listOf("p?n=5"), follow(one, 5, "p?n=5"))
        assertEquals("told apart by what follows the ? only: by number", listOf("p?n=6"), follow(one, 6, "p?n=6"))
    }
}

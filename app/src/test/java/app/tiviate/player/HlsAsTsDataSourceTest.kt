package app.tiviate.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsExtractor
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.time.Duration
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/** Reports 278, 279, 330: an HLS list of MPEG-TS segments served as one TS stream, against a test server. */
@RunWith(RobolectricTestRunner::class)
class HlsAsTsDataSourceTest {
    /** A list's answers in turn (the last one repeats), and segments' bytes, by path. */
    private val lists = HashMap<String, ArrayDeque<String>>()
    private val files = HashMap<String, ByteArray>()
    private val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                asked += path
                lists[path]?.let { answers -> return MockResponse().setBody(if (answers.size > 1) answers.removeFirst() else answers.first()) }
                files[path]?.let { return MockResponse().setBody(Buffer().write(it)) }
                return MockResponse().setResponseCode(404)
            }
        }
        start()
    }
    private var clock = 0L
    private val waits = mutableListOf<Long>()

    @After fun stop() = server.shutdown()

    @Test
    fun aLiveListIsFollowedAsItGrowsEachSegmentOnceInOrder() {
        (7..10).forEach { segment(it) }
        lists["/live.m3u8"] = ArrayDeque(
            listOf(
                list(7, 7..8),
                list(7, 7..9),
                list(7, 7..9), // not grown yet
                list(8, 8..10, ended = true),
            ),
        )

        val bytes = readAll("/live.m3u8")

        assertArrayEquals((7..10).map { segmentBytes(it) }.reduce(ByteArray::plus), bytes)
        assertEquals(
            listOf("/live.m3u8", "/s7.ts", "/s8.ts", "/live.m3u8", "/s9.ts", "/live.m3u8", "/live.m3u8", "/s10.ts"),
            asked.toList(),
        )
        // A target duration (2 s) after the list grew, half that after it didn't.
        assertEquals(listOf(2_000L, 2_000L, 1_000L), waits)
    }

    /** Report 662: two servers behind one address numbered the same parts differently, and parts came twice or never. */
    @Test
    fun partsNumberedDifferentlyByAnotherServerComeOnce() {
        (7..12).forEach { segment(it) }
        lists["/live.m3u8"] = ArrayDeque(
            listOf(
                list(7, 7..9),
                list(4, 8..10), // the other server: part 8 is its number 4
                list(9, 9..11),
                list(6, 10..12, ended = true),
            ),
        )
        assertArrayEquals((7..12).map { segmentBytes(it) }.reduce(ByteArray::plus), readAll("/live.m3u8"))
    }

    @Test
    fun aLiveListStartsWherePlayersJoin() {
        (0..5).forEach { segment(it) }
        // Three target durations (6 s) back from the end: the last three segments.
        lists["/live.m3u8"] = ArrayDeque(listOf(list(0, 0..5), list(0, 0..5, ended = true)))
        assertArrayEquals((3..5).map { segmentBytes(it) }.reduce(ByteArray::plus), readAll("/live.m3u8"))

        // The server's HOLD-BACK (2 s) instead, when it gives one.
        lists["/held.m3u8"] = ArrayDeque(
            listOf(list(0, 0..5, extra = "#EXT-X-SERVER-CONTROL:HOLD-BACK=2.0\n"), list(0, 0..5, ended = true)),
        )
        assertArrayEquals(segmentBytes(5), readAll("/held.m3u8"))
    }

    @Test
    fun anEndedListOfTheBestVariantIsServedToItsEnd() {
        (5..6).forEach { segment(it) }
        lists["/master.m3u8"] = ArrayDeque(
            listOf("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nhigh.m3u8\n"),
        )
        lists["/high.m3u8"] = ArrayDeque(listOf(list(5, 5..6, ended = true)))

        assertArrayEquals(segmentBytes(5) + segmentBytes(6), readAll("/master.m3u8"))
        assertEquals(listOf("/master.m3u8", "/high.m3u8", "/s5.ts", "/s6.ts"), asked.toList())
        assertTrue("an ended list isn't asked for again", waits.isEmpty())
    }

    @Test
    fun listsItCantServeAsOneStreamAreRefusedSoTheHlsPlayerTakesThem() {
        segment(0)
        files["/id3.aac"] = "ID3 packed sound".toByteArray()
        lists["/fmp4.m3u8"] = ArrayDeque(listOf(list(0, 0..0, ended = true, extra = "#EXT-X-MAP:URI=\"init.mp4\"\n")))
        lists["/key.m3u8"] = ArrayDeque(listOf(list(0, 0..0, ended = true, extra = "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n")))
        lists["/sound.m3u8"] = ArrayDeque(
            listOf(
                "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Russian\",LANGUAGE=\"ru\",URI=\"ru.m3u8\"\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\"\nvideo.m3u8\n",
            ),
        )
        lists["/packed.m3u8"] = ArrayDeque(listOf("#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2.0,\nid3.aac\n#EXT-X-ENDLIST\n"))
        lists["/ranges.m3u8"] = ArrayDeque(listOf("#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2.0,\n#EXT-X-BYTERANGE:5@0\ns0.ts\n#EXT-X-ENDLIST\n"))

        for (path in listOf("/fmp4.m3u8", "/key.m3u8", "/sound.m3u8", "/packed.m3u8", "/ranges.m3u8")) {
            val source = source()
            // A ParserException: the player doesn't retry it, and the engine goes back to the HLS player at once.
            assertThrows(path, ParserException::class.java) { source.open(DataSpec(Uri.parse(server.url(path).toString()))) }
            source.close()
        }
    }

    @Test
    fun anErrorBeforeAnyDataReachesThePlayer() {
        val gone = source()
        val missing = assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) { gone.open(DataSpec(Uri.parse(server.url("/gone.m3u8").toString()))) }
        assertEquals(404, missing.responseCode)
        gone.close()

        // The list loads but its first segment doesn't.
        lists["/live.m3u8"] = ArrayDeque(listOf(list(0, 0..1)))
        val segment = source()
        assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) { segment.open(DataSpec(Uri.parse(server.url("/live.m3u8").toString()))) }
        segment.close()
    }

    @Test
    fun bothSoundTracksOfTheSegmentsAreFound() {
        // ffmpeg: two AAC tracks (rus, eng) in one MPEG-TS, cut between packets into two segments.
        val ts = javaClass.getResourceAsStream("/two-sound-tracks.ts")!!.use { it.readBytes() }
        val cut = ts.size / 188 / 2 * 188
        files["/s0.ts"] = ts.copyOfRange(0, cut)
        files["/s1.ts"] = ts.copyOfRange(cut, ts.size)
        lists["/two.m3u8"] = ArrayDeque(listOf(list(0, 0..1, ended = true)))
        val source = source()
        source.open(DataSpec(Uri.parse(server.url("/two.m3u8").toString())))
        val output = Output()
        val extractor = TsExtractor()
        extractor.init(output)
        val input = DefaultExtractorInput(source, 0, C.LENGTH_UNSET.toLong())
        val holder = PositionHolder()
        @Suppress("ControlFlowWithEmptyBody")
        while (extractor.read(input, holder) == Extractor.RESULT_CONTINUE) {}
        source.close()

        assertEquals(listOf("ru", "en"), output.audio.map { it.language })
        assertEquals(ts.size.toLong(), input.position)
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun thePlayerListsBothSoundTracks() {
        val ts = javaClass.getResourceAsStream("/two-sound-tracks.ts")!!.use { it.readBytes() }
        val cut = ts.size / 188 / 2 * 188
        files["/s0.ts"] = ts.copyOfRange(0, cut)
        files["/s1.ts"] = ts.copyOfRange(cut, ts.size)
        lists["/two.m3u8"] = ArrayDeque(listOf(list(0, 0..1, ended = true)))
        val context = ApplicationProvider.getApplicationContext<Context>()
        // No sound renderer: the tracks the stream offers are listed all the same.
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
                eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
            ) = Unit
        }
        val player = ExoPlayer.Builder(context, renderers).build()
        var languages: List<String?> = emptyList()
        try {
            player.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: Tracks) {
                    languages = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.map { it.getTrackFormat(0).language }
                }
            })
            player.setMediaSource(
                ProgressiveMediaSource.Factory({ HlsAsTsDataSource(OkHttpDataSource.Factory(OkHttpClient()).createDataSource()) }, DefaultExtractorsFactory())
                    .createMediaSource(MediaItem.fromUri(server.url("/two.m3u8").toString())),
            )
            player.prepare()
            val main = shadowOf(Looper.getMainLooper())
            var waited = 0
            while (languages.isEmpty() && waited < 10_000) {
                Thread.sleep(50) // the loading thread reads the segments
                main.idleFor(Duration.ofMillis(100))
                waited += 50
            }
        } finally {
            player.release()
        }

        assertEquals(listOf("ru", "en"), languages)
    }

    private fun source() = HlsAsTsDataSource(OkHttpDataSource.Factory(OkHttpClient()).createDataSource(), sleep = { waits += it; clock += it }, now = { clock })

    private fun readAll(path: String): ByteArray {
        val source = source()
        source.open(DataSpec(Uri.parse(server.url(path).toString())))
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(3)
        try {
            while (true) {
                val n = source.read(buffer, 0, buffer.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, n)
            }
        } finally {
            source.close()
        }
        return out.toByteArray()
    }

    /** A media list of 2-second segments s<n>.ts numbered from [sequence]. */
    private fun list(sequence: Int, segments: IntRange, ended: Boolean = false, extra: String = "") = buildString {
        append("#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:$sequence\n").append(extra)
        segments.forEach { append("#EXTINF:2.0,\ns$it.ts\n") }
        if (ended) append("#EXT-X-ENDLIST\n")
    }

    private fun segment(n: Int) { files["/s$n.ts"] = segmentBytes(n) }

    /** Starts with the MPEG-TS sync byte, as every TS segment does. */
    private fun segmentBytes(n: Int) = byteArrayOf(0x47, n.toByte(), n.toByte(), n.toByte(), 0x47)

    private class Output : ExtractorOutput {
        val audio = mutableListOf<Format>()
        override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
            override fun format(format: Format) { if (type == C.TRACK_TYPE_AUDIO && audio.none { it.id == format.id }) audio += format }
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
                input.read(ByteArray(length), 0, length)
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {}
        }
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) {}
    }
}

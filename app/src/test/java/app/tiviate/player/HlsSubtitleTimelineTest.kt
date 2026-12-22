package app.tiviate.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Duration
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/**
 * Repro for the subtitle timeline skew seen on live IPTV: a local HLS playlist of real MPEG-TS
 * segments with DVB subtitles is played through the same extractor configuration the app uses.
 * The DVB pages are expected where ffmpeg's PCR clamp puts them (the arrival PCR of each page),
 * not at their own PTS (which runs on another epoch and wanders relative to the stream by a few
 * hundred milliseconds per page).
 *
 * The fixture path comes from the [FIXTURE_PROPERTY] Java property or the `HLS_FIXTURE` environment variable;
 * without the broadcaster fixture the test is skipped.
 */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class HlsSubtitleTimelineTest {

    private companion object {
        const val FIXTURE_PROPERTY = "hlsFixture"

        /** A DVB page can land one video frame (33 ms) off the last ordinary sample; ffmpeg's PCR snap is within that. */
        const val PAGE_TOLERANCE_US = 100_000L

        /** The text-only player's simulated clock moves in 200 ms steps. */
        const val ARRIVAL_TOLERANCE_US = 750_000L
    }

    private fun fixturePlaylist(): File {
        val path = System.getProperty(FIXTURE_PROPERTY) ?: System.getenv("HLS_FIXTURE")
        assumeTrue("HLS fixture not set (pass -DhlsFixture=... or HLS_FIXTURE=...)", !path.isNullOrBlank())
        val playlist = File(path!!)
        assumeTrue("HLS fixture not present at $playlist", playlist.exists())
        return playlist
    }

    private fun playlistSegments(playlist: File): List<File> =
        playlist.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { playlist.parentFile!!.resolve(it) }

    /** Feeds one segment straight to the TS extractor with the subtitle clock guard. */
    @Test
    fun bareTsExtractorPutsSubtitlePagesOnTheStreamClock() {
        val playlist = fixturePlaylist()
        val segment = playlistSegments(playlist).first()
        val extractor = TsExtractor(
            TsExtractor.MODE_HLS,
            0,
            DefaultSubtitleParserFactory(),
            TimestampAdjuster(0),
            SubtitleClockPayloadReaderFactory(0, emptyList()),
            TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
        )
        assertPages(segment, readPages(extractor, segment.readBytes()))
    }

    /** Raw MPEG-TS links and archives use DefaultMediaSourceFactory: its TS extractor gets the same guard. */
    @Test
    fun plainTsExtractorsFactoryPutsSubtitlePagesOnTheStreamClock() {
        val playlist = fixturePlaylist()
        val segment = playlistSegments(playlist).first()
        val payloadReaderFlags =
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        val subtitleFormats = listOf(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).build())
        val delegate = DefaultExtractorsFactory()
            .setTsExtractorFlags(payloadReaderFlags)
            .setConstantBitrateSeekingEnabled(true)
            .setTsSubtitleFormats(subtitleFormats)
        val factory = SubtitleClockExtractorsFactory(delegate, payloadReaderFlags, subtitleFormats)
        val extractor = factory.createExtractors(Uri.fromFile(segment), emptyMap()).filterIsInstance<TsExtractor>().single()
        assertPages(segment, readPages(extractor, segment.readBytes()))
    }

    private fun assertPages(segment: File, pages: List<Long>) {
        val expected = expectedPageTimes(listOf(segment))
        assertTrue("no pages parsed from $segment", expected.isNotEmpty())
        assertEquals("pages at $pages, expected $expected", expected.size, pages.size)
        for (i in expected.indices) {
            assertEquals(
                "page $i is at ${pages[i] / 1000.0} ms, expected ${expected[i] / 1000.0} ms",
                expected[i].toDouble(), pages[i].toDouble(), PAGE_TOLERANCE_US.toDouble(),
            )
        }
    }

    private fun readPages(extractor: TsExtractor, data: ByteArray): List<Long> {
        val pages = ArrayList<Long>()
        val output = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
                override fun format(format: Format) = Unit
                override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
                    input.read(ByteArray(length), 0, length)
                override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                    // A page's transcoded cue sample is kilobytes; an empty/stub cue is ~264 bytes.
                    if (type == C.TRACK_TYPE_TEXT && size > 1000) pages += timeUs
                }
            }
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        }
        extractor.init(output)
        var pos = 0
        // Unknown length: a single-PMT TS extractor otherwise reads the tail to find the duration first.
        val input: ExtractorInput = DefaultExtractorInput(
            DataReader { target, offset, length ->
                if (pos >= data.size) C.RESULT_END_OF_INPUT else {
                    val n = minOf(length, data.size - pos)
                    System.arraycopy(data, pos, target, offset, n)
                    pos += n
                    n
                }
            }, 0, C.LENGTH_UNSET.toLong(),
        )
        val holder = PositionHolder()
        while (extractor.read(input, holder) == Extractor.RESULT_CONTINUE) Unit
        return pages
    }

    @Test
    fun subtitleCuesStayOnTheStreamClockDuringPlayback() {
        val playlist = fixturePlaylist()
        val expected = expectedPageTimes(playlistSegments(playlist))
        val context = ApplicationProvider.getApplicationContext<Context>()

        val shown = ArrayList<Pair<Long, Long>>() // cue presentation time, player position (µs)
        var player: ExoPlayer? = null
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
            ) = Unit

            override fun buildAudioRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
                eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
            ) = Unit

            override fun buildTextRenderers(
                context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>,
            ) {
                val logged = object : TextOutput {
                    override fun onCues(cueGroup: CueGroup) {
                        if (cueGroup.cues.isNotEmpty()) shown += cueGroup.presentationTimeUs to (player?.currentPosition ?: -1L) * 1000
                        output.onCues(cueGroup)
                    }
                }
                out.add(
                    TextRenderer(logged, outputLooper).apply {
                        @Suppress("DEPRECATION")
                        experimentalSetLegacyDecodingEnabled(true)
                    },
                )
            }
        }

        val exoPlayer = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(DefaultTrackSelector(context))
            .build()
        player = exoPlayer
        var simulatedMs = 0L
        try {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                .setPreferredTextLanguage("por")
                .setSelectUndeterminedTextLanguage(true)
                .build()
            val dataSource = DefaultDataSource.Factory(context)
            exoPlayer.setMediaSource(
                HlsMediaSource.Factory(dataSource)
                    .setExtractorFactory(SubtitleClockHlsExtractorFactory())
                    .createMediaSource(MediaItem.fromUri(playlist.toURI().toString())),
            )
            exoPlayer.prepare()
            exoPlayer.play()

            val main = shadowOf(Looper.getMainLooper())
            while (shown.size < expected.size && simulatedMs < 90_000) {
                Thread.sleep(50) // let the playback thread read and parse the segments
                main.idleFor(Duration.ofMillis(200))
                simulatedMs += 200
            }
        } finally {
            exoPlayer.release()
        }

        assertEquals("cues did not all arrive in $simulatedMs ms", expected.size, shown.size)
        for (i in expected.indices) {
            val (presentationUs, positionUs) = shown[i]
            assertEquals(
                "page $i shown at ${presentationUs / 1000.0} ms, expected ${expected[i] / 1000.0} ms",
                expected[i].toDouble(), presentationUs.toDouble(), PAGE_TOLERANCE_US.toDouble(),
            )
            assertTrue(
                "page $i at ${presentationUs / 1000} ms arrived while the player was at ${positionUs / 1000} ms",
                abs(presentationUs - positionUs) < ARRIVAL_TOLERANCE_US,
            )
        }
    }
}

/**
 * Where ffmpeg puts each complete DVB subtitle page: the PCR at the packet carrying it, relative
 * to the first video PTS (the HLS timeline's zero). A page is the large PES (the stub PES are tiny).
 */
private fun expectedPageTimes(segments: List<File>): List<Long> {
    var firstVideoPtsUs = C.TIME_UNSET
    var lastPcrUs = C.TIME_UNSET
    val pagePcrUs = ArrayList<Long>()
    val ptsUs: (ByteArray, Int) -> Long = { b, i ->
        val p = (((b[i + 9].toInt() ushr 1) and 7).toLong() shl 30) or
            ((b[i + 10].toInt() and 0xff).toLong() shl 22) or
            (((b[i + 11].toInt() ushr 1) and 0x7f).toLong() shl 15) or
            ((b[i + 12].toInt() and 0xff).toLong() shl 7) or
            (((b[i + 13].toInt() ushr 1) and 0x7f).toLong())
        p * 1_000_000L / 90_000L
    }
    for (segment in segments) {
        val data = segment.readBytes()
        for (off in 0 until data.size step 188) {
            if (off + 188 > data.size || data[off] != 0x47.toByte()) continue
            val pid = ((data[off + 1].toInt() and 0x1f) shl 8) or (data[off + 2].toInt() and 0xff)
            val pusi = data[off + 1].toInt() and 0x40 != 0
            val afc = (data[off + 3].toInt() ushr 4) and 3
            var i = off + 4
            if (afc and 2 != 0) {
                val len = data[i].toInt() and 0xff
                if (len >= 7 && data[i + 1].toInt() and 0x10 != 0) {
                    val base = ((data[i + 2].toLong() and 0xff) shl 25) or
                        ((data[i + 3].toLong() and 0xff) shl 17) or
                        ((data[i + 4].toLong() and 0xff) shl 9) or
                        ((data[i + 5].toLong() and 0xff) shl 1) or
                        ((data[i + 6].toLong() and 0x80) ushr 7)
                    val ext = ((data[i + 6].toLong() and 1) shl 8) or (data[i + 7].toLong() and 0xff)
                    lastPcrUs = base * 1_000_000L / 90_000L + ext * 1_000_000L / 27_000_000L
                }
                i += 1 + len
            }
            if (afc and 1 == 0 || !pusi || i + 14 > off + 188) continue
            if (data[i].toInt() != 0 || data[i + 1].toInt() != 0 || data[i + 2].toInt() != 1) continue
            val headerFlags = data[i + 7].toInt()
            if (headerFlags and 0x80 == 0) continue
            val payloadLength = ((data[i + 4].toInt() and 0xff) shl 8) or (data[i + 5].toInt() and 0xff)
            when (pid) {
                0x100 -> if (firstVideoPtsUs == C.TIME_UNSET) firstVideoPtsUs = ptsUs(data, i)
                0x102 -> if (payloadLength > 100 && lastPcrUs != C.TIME_UNSET) pagePcrUs += lastPcrUs
            }
        }
    }
    return pagePcrUs.map { it - firstVideoPtsUs }
}

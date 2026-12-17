package app.tiviate.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Duration
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/**
 * Repro for the subtitle timeline skew seen on live IPTV: a local HLS playlist of real MPEG-TS
 * segments with DVB subtitles is played through the same extractor configuration the app uses,
 * and each cue group's presentation time is compared with the player position when it arrives.
 *
 * The fixture path comes from [FIXTURE_PROPERTY]; without it the test is skipped.
 */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class HlsSubtitleTimelineTest {

    private companion object {
        const val FIXTURE_PROPERTY = "hlsFixture"
        const val TOLERANCE_US = 5_000_000L
    }

    private var player: ExoPlayer? = null

    /** Feeds one segment straight to the TS extractor: is the subtitle timestamp already broken there? */
    @Test
    fun bareTsExtractorKeepsSubtitleTimestampsNearVideo() {
        val segment = File(System.getProperty(FIXTURE_PROPERTY) ?: "/tmp/opencode/tiv/fixture/playlist.m3u8").parentFile?.resolve("s0.ts")
        assumeTrue("TS fixture not present at $segment", segment?.exists() == true)
        val data = segment!!.readBytes()
        val times = LinkedHashMap<String, MutableList<Long>>()
        val extractor = androidx.media3.extractor.ts.TsExtractor(
            androidx.media3.extractor.ts.TsExtractor.MODE_HLS,
            0,
            androidx.media3.extractor.text.DefaultSubtitleParserFactory(),
            androidx.media3.common.util.TimestampAdjuster(0),
            SubtitleClockPayloadReaderFactory(0, emptyList()),
            androidx.media3.extractor.ts.TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
        )
        val output = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                val delegate = object : TrackOutput {
                    var mime: String? = null
                    override fun format(format: Format) { mime = format.sampleMimeType; println("DIAG raw format id=$id type=$type ${format.sampleMimeType}") }
                    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = input.read(ByteArray(length), 0, length)
                    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        val key = "$mime/$type"
                        val list = times.getOrPut(key) { ArrayList() }
                        if (list.size < 6) { list += timeUs; println("DIAG raw sample $key timeUs=$timeUs") }
                    }
                }
                return delegate
            }
            override fun endTracks() {}
            override fun seekMap(seekMap: SeekMap) {}
        }
        extractor.init(output)
        var pos = 0
        val input = androidx.media3.extractor.DefaultExtractorInput(
            androidx.media3.common.DataReader { target, offset, length ->
                if (pos >= data.size) androidx.media3.common.C.RESULT_END_OF_INPUT else {
                    val n = minOf(length, data.size - pos); System.arraycopy(data, pos, target, offset, n); pos += n; n
                }
            }, 0, data.size.toLong(),
        )
        val holder = androidx.media3.extractor.PositionHolder()
        while (extractor.read(input, holder) == androidx.media3.extractor.Extractor.RESULT_CONTINUE) { }
        val video = times.entries.firstOrNull { it.key.endsWith("/2") }?.value?.firstOrNull()
        val text = times.entries.firstOrNull { it.key.endsWith("/${C.TRACK_TYPE_TEXT}") }?.value?.firstOrNull()
        assertTrue("no video sample", video != null)
        assertTrue("no subtitle sample", text != null)
        assertTrue("subtitle $text is far from video $video", abs(text!! - video!!) < TOLERANCE_US)
    }

    @Test
    fun subtitleCuesArriveOnThePlaybackTimeline() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        val playlist = File(System.getProperty(FIXTURE_PROPERTY) ?: "/tmp/opencode/tiv/fixture/playlist.m3u8")
        assumeTrue("HLS fixture not present at $playlist", playlist.exists())
        val context = ApplicationProvider.getApplicationContext<Context>()

        val shown = ArrayList<Pair<Long, Long>>() // cue presentation time, player position (µs)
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

        // Logs the sample timestamps each track is fed, to tell an extractor skew from a renderer one.
        val clockFactory = SubtitleClockHlsExtractorFactory()
        val diagExtractorFactory = object : HlsExtractorFactory by clockFactory {
            override fun createExtractor(
                uri: android.net.Uri, format: Format, muxedCaptionFormats: List<Format>?,
                timestampAdjuster: androidx.media3.common.util.TimestampAdjuster, responseHeaders: Map<String, List<String>>,
                sniffingExtractorInput: ExtractorInput, playerId: PlayerId,
            ): HlsMediaChunkExtractor = DiagChunkExtractor(
                clockFactory.createExtractor(uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId),
                timestampAdjuster,
            )
        }

        val exoPlayer = ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(DefaultTrackSelector(context))
            .build()
        player = exoPlayer
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .setPreferredTextLanguage("por")
            .setSelectUndeterminedTextLanguage(true)
            .build()
        val dataSource = DefaultDataSource.Factory(context)
        exoPlayer.setMediaSource(
            HlsMediaSource.Factory(dataSource).setExtractorFactory(diagExtractorFactory).createMediaSource(MediaItem.fromUri(playlist.toURI().toString())),
        )
        exoPlayer.prepare()
        exoPlayer.play()

        val main = shadowOf(Looper.getMainLooper())
        var simulatedMs = 0L
        while (shown.size < 3 && simulatedMs < 120_000) {
            Thread.sleep(100) // let the playback thread read and parse the segments
            main.idleFor(Duration.ofMillis(200))
            simulatedMs += 200
        }
        val tracks = exoPlayer.currentTracks.groups.joinToString("; ") { g ->
            "type=${g.type} n=${g.length} sel=${(0 until g.length).any { g.isTrackSelected(it) }}"
        }
        println("DIAG state=${exoPlayer.playbackState} pos=${exoPlayer.currentPosition} cues=$shown tracks=[$tracks]")
        exoPlayer.release()

        assertTrue("no subtitle cues arrived in ${simulatedMs}ms of playback", shown.isNotEmpty())
        for ((presentationUs, positionUs) in shown) {
            assertTrue(
                "cue at ${presentationUs / 1000}ms arrived while the player was at ${positionUs / 1000}ms",
                abs(presentationUs - positionUs) < TOLERANCE_US,
            )
        }
    }
}

/** Passes the extractor through, logging the timestamps of the samples fed to each track output. */
private class DiagChunkExtractor(
    private val base: HlsMediaChunkExtractor,
    private val adjuster: androidx.media3.common.util.TimestampAdjuster,
) : HlsMediaChunkExtractor by base {
    private var textSamples = 0
    private var videoSamples = 0

    override fun init(extractorOutput: ExtractorOutput) {
        base.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                val delegate = extractorOutput.track(id, type)
                return object : TrackOutput {
                    override fun format(format: Format) {
                        println("DIAG format id=$id type=$type mime=${format.sampleMimeType} lang=${format.language}")
                        delegate.format(format)
                    }

                    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
                        delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)

                    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) =
                        delegate.sampleData(data, length, sampleDataPart)

                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        when (type) {
                            C.TRACK_TYPE_TEXT -> if (textSamples++ < 12) println("DIAG text sample id=$id timeUs=$timeUs adjusterOffset=${adjuster.timestampOffsetUs} lastAdjusted=${adjuster.lastAdjustedTimestampUs}")
                            C.TRACK_TYPE_VIDEO -> if (videoSamples++ < 400 && videoSamples % 40 == 0) println("DIAG video sample id=$id timeUs=$timeUs adjusterOffset=${adjuster.timestampOffsetUs} lastAdjusted=${adjuster.lastAdjustedTimestampUs}")
                        }
                        delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                    }
                }
            }

            override fun endTracks() = extractorOutput.endTracks()
            override fun seekMap(seekMap: SeekMap) = extractorOutput.seekMap(seekMap)
        })
    }
}

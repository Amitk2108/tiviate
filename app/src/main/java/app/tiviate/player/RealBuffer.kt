package app.tiviate.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import app.tiviate.data.BufferPreset

/**
 * Media3's load control, told when what counts as loaded isn't there. An HLS part counts for the time its list gives it,
 * not for the pictures and sound in it. When a list jumps ahead (another server's clock, parts without content), Media3
 * stopped loading as "enough" was loaded, both decoders ran dry, and nothing was loaded until the stream started again
 * (reports 661, 680, 707: 18 to 31 s "loaded", nothing to play, a stop of 20 s). [untrueMs] is left out of what is loaded,
 * and so is what [arrived] shows to be missing: parts a little shorter than their list says (GitHub #238: 6.00 s for 6.09 s)
 * add up to seconds within minutes.
 */
@UnstableApi
internal class RealLoadControl(preset: BufferPreset, targetBytes: Int) : DefaultLoadControl(
    DefaultAllocator(/* trimOnReset = */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    // Each time twice: for streams and for local files.
    preset.minMs, preset.minMs, preset.maxMs, preset.maxMs, preset.startMs, preset.startMs, preset.restartMs, preset.restartMs,
    // The byte limit wins over time: a film downloads faster than it plays, and the time-first buffer (~144 MB) filled a
    // Fire TV's 384 MB heap while a film played (reports 280, 291). Playback starts once the limit is reached, so nothing
    // waits for time that no longer fits.
    targetBytes, /* prioritizeTimeOverSizeThresholds = */ false, /* ... for local files = */ false,
    /* backBufferDurationMs = */ 0, /* retainBackBufferFromKeyframe = */ false,
) {
    @Volatile var untrueMs = 0L

    /** Of the stream that plays now; a new one for each start, as a reader of the last stream may still be at work. */
    @Volatile var arrived = Arrived()

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean = super.shouldContinueLoading(real(parameters, untrueMs))

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean = super.shouldStartPlayback(real(parameters, 0))

    private fun real(parameters: LoadControl.Parameters, untrueMs: Long): LoadControl.Parameters = with(parameters) {
        val loadedUs = reallyLoadedUs((bufferedDurationUs - untrueMs * 1_000).coerceAtLeast(0), playbackPositionUs, arrived.untilUs)
        if (loadedUs == bufferedDurationUs) return parameters
        LoadControl.Parameters(
            playerId, timeline, mediaPeriodId, playbackPositionUs, loadedUs,
            playbackSpeed, playWhenReady, rebuffering, targetLiveOffsetUs, lastRebufferRealtimeMs,
        )
    }
}

/** The time of the last picture or sound read from an HLS channel's parts, on the clock of the playback position. */
internal class Arrived {
    @Volatile var untilUs = C.TIME_UNSET
}

/**
 * How much there is to play: as much as the list says, or less when less has arrived. Something that arrived well behind
 * the playback position (after a seek, or a stream whose clock jumped back) says nothing about it: the list counts then.
 */
internal fun reallyLoadedUs(listedUs: Long, positionUs: Long, arrivedUs: Long): Long =
    if (arrivedUs == C.TIME_UNSET || arrivedUs < positionUs - 1_000_000) listedUs
    else minOf(listedUs, (arrivedUs - positionUs).coerceAtLeast(0))

/** The HLS readers of [base], noting in [arrived] how far the pictures and sound they read reach. */
@UnstableApi
internal class ArrivingHlsExtractors(private val base: HlsExtractorFactory, private val arrived: Arrived) : HlsExtractorFactory {
    override fun createExtractor(
        uri: Uri, format: Format, muxedCaptionFormats: List<Format>?, timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>, sniffingExtractorInput: ExtractorInput, playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        val reader = base.createExtractor(uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId)
        // Bare sound files (.aac) count from 0 in each part: their times say nothing here.
        return if (reader.isPackedAudioExtractor()) reader else Arriving(reader)
    }

    // Kotlin's "by" leaves out an interface's default methods, so each is passed on by hand.
    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory) = apply { base.setSubtitleParserFactory(subtitleParserFactory) }
    override fun experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction: Boolean) = apply { base.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction) }
    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int) =
        apply { base.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies) }
    override fun getOutputTextFormat(sourceFormat: Format): Format = base.getOutputTextFormat(sourceFormat)

    private inner class Arriving(private val reader: HlsMediaChunkExtractor) : HlsMediaChunkExtractor by reader {
        override fun init(output: ExtractorOutput) = reader.init(
            object : ExtractorOutput by output {
                override fun track(id: Int, type: Int): TrackOutput =
                    output.track(id, type).let { if (type == C.TRACK_TYPE_VIDEO || type == C.TRACK_TYPE_AUDIO) Noted(it) else it }
            },
        )

        override fun recreate(): HlsMediaChunkExtractor = Arriving(reader.recreate())
    }

    private inner class Noted(private val track: TrackOutput) : TrackOutput by track {
        override fun durationUs(durationUs: Long) = track.durationUs(durationUs)

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            arrived.untilUs = timeUs
            track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
    }
}

/** The player waits although enough counts as loaded, and no decoder has been given anything for [samples] samples in a row. */
internal class EmptyBufferWatch(private val samples: Int = 3) {
    private var given = -1
    private var same = 0

    /** [waiting]: loading with enough loaded. [givenNow]: what both decoders were given so far. True once for each such stop. */
    fun onSample(waiting: Boolean, givenNow: Int): Boolean {
        if (!waiting || givenNow != given) {
            given = givenNow
            same = 0
            return false
        }
        return ++same == samples
    }
}

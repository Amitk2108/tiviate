package app.tiviate.player

import android.net.Uri
import android.text.TextUtils
import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import java.io.EOFException

/**
 * Some providers mux DVB subtitles with PTS from a clock hours away from the rest of the stream
 * (a Brazilian movie channel runs its subtitle PID ~4776 s behind). Media3 trusts them, so the
 * text renderer sees every page as long past and shows it the moment it is read: subtitles early,
 * in bursts. ffmpeg clamps every DVB subtitle PES whose PTS is behind the PCR to the current PCR
 * for exactly this reason (mpegts.c, fix_teletext_pts); this does the same against the stream's
 * own clock (the newest ordinary sample seen by the TS readers).
 */
@UnstableApi
internal class SubtitleClockPayloadReaderFactory(
    flags: Int,
    subtitleFormats: List<Format>,
    /** The video in whole pictures as well (WholePictures.kt); [joinFields] as there. */
    wholePictures: Boolean = false,
    joinFields: Boolean = false,
) : TsPayloadReader.Factory {

    private val delegate: TsPayloadReader.Factory = DolbyGuardReaders(DefaultTsPayloadReaderFactory(flags, subtitleFormats)).let { if (wholePictures) WholePictureReaders(it, joinFields) else it }

    /** One clock for every track of this extractor. */
    private val clock = SubtitleStreamClock()

    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> = delegate.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? {
        val reader = delegate.createPayloadReader(streamType, esInfo) ?: return null
        val isSubtitle = streamType == TsExtractor.TS_STREAM_TYPE_DVBSUBS
        return ClockFixingReader(reader, clock, isSubtitle)
    }

    /**
     * Forwards one reader. Samples of ordinary tracks feed [clock]; DVB subtitle samples are put
     * on it when their PID runs on another clock.
     */
    private class ClockFixingReader(
        private val reader: TsPayloadReader,
        private val clock: SubtitleStreamClock,
        private val isSubtitle: Boolean,
    ) : TsPayloadReader {

        override fun init(timestampAdjuster: TimestampAdjuster, output: ExtractorOutput, idGenerator: TsPayloadReader.TrackIdGenerator) {
            reader.init(
                timestampAdjuster,
                object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput {
                        val track = output.track(id, type)
                        return if (isSubtitle && type == C.TRACK_TYPE_TEXT) FixingTrackOutput(track) else ObservingTrackOutput(track)
                    }

                    override fun endTracks() = output.endTracks()

                    override fun seekMap(seekMap: SeekMap) = output.seekMap(seekMap)
                },
                idGenerator,
            )
        }

        override fun seek() {
            // A seek or continuity discontinuity restarts the timeline: forget the old high-watermark.
            clock.reset()
            reader.seek()
        }

        override fun consume(data: ParsableByteArray, flags: Int) = reader.consume(data, flags)

        private inner class FixingTrackOutput(private val track: TrackOutput) : TrackOutput by track {
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) =
                track.sampleMetadata(clock.fix(timeUs), flags, size, offset, cryptoData)
        }

        private inner class ObservingTrackOutput(private val track: TrackOutput) : TrackOutput by track {
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                clock.observe(timeUs)
                track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            }
        }
    }

}

/**
 * The stream's clock: the newest sample time of the ordinary tracks. Kept per extractor.
 * A subtitle PID hours off it is on another epoch; [fix] puts each sample on the ordinary clock,
 * as ffmpeg clamps it to the PCR: the raw offset between the two clocks varies by a few hundred
 * milliseconds over a few segments, so one constant correction would not stay in step with the
 * stream. A healthy PID (within [MAX_SKEW_US] of the clock when first seen) is left untouched;
 * once a PID is latched as skewed, every sample stays on the stream clock until [reset].
 */
internal class SubtitleStreamClock {
    private var latestUs = C.TIME_UNSET
    private var skewed = false

    fun observe(timeUs: Long) {
        if (timeUs != C.TIME_UNSET && (latestUs == C.TIME_UNSET || timeUs > latestUs)) latestUs = timeUs
    }

    fun fix(timeUs: Long): Long {
        val streamUs = latestUs
        // No ordinary sample yet: nothing to compare against, so the raw time is all there is.
        if (timeUs == C.TIME_UNSET || streamUs == C.TIME_UNSET) return timeUs
        if (!skewed) {
            if (kotlin.math.abs(timeUs - streamUs) <= MAX_SKEW_US) return timeUs
            // Latched: a PID this far off is on another epoch, and stays there until reset().
            skewed = true
        }
        return streamUs
    }

    /** A seek or discontinuity put the stream on a new timeline. */
    fun reset() {
        latestUs = C.TIME_UNSET
        skewed = false
    }

    internal companion object {
        /** A subtitle a moment before its picture is normal; hours before it is a broken clock. */
        const val MAX_SKEW_US = 10_000_000L
    }
}

/**
 * [ExtractorsFactory] that replaces the delegate's plain MPEG-TS extractor with one whose subtitles
 * get the clock guard (see [SubtitleClockPayloadReaderFactory]). Other containers and extractors
 * are passed through. Used for raw `.ts` live links and TS archives, which do not go through HLS.
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
@UnstableApi
internal class SubtitleClockExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val tsPayloadReaderFlags: Int,
    private val tsSubtitleFormats: List<Format>,
    /** The readers of each TS extractor made: the subtitle clock guard, or another set (WholePictures.kt). */
    private val readers: () -> TsPayloadReader.Factory = { SubtitleClockPayloadReaderFactory(tsPayloadReaderFlags, tsSubtitleFormats) },
) : ExtractorsFactory {

    private var subtitleParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var textTrackTranscodingEnabled = true

    override fun createExtractors(): Array<Extractor> = guard(delegate.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        guard(delegate.createExtractors(uri, responseHeaders))

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        this.subtitleParserFactory = subtitleParserFactory
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        this.textTrackTranscodingEnabled = textTrackTranscodingEnabled
        delegate.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory {
        delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
        return this
    }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory {
        delegate.setParseHagcMetadata(parseHagcMetadata)
        return this
    }

    private fun guard(extractors: Array<Extractor>): Array<Extractor> {
        var replaced = false
        val guarded = Array(extractors.size) { i ->
            val extractor = extractors[i]
            if (extractor is TsExtractor) {
                replaced = true
                val extractorFlags = if (textTrackTranscodingEnabled) 0 else TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA
                val parserFactory = if (textTrackTranscodingEnabled) subtitleParserFactory else SubtitleParser.Factory.UNSUPPORTED
                // The delegate's TS settings are not readable, so its defaults are repeated here:
                // single PMT and the default timestamp search, as EXTRACTORS in Media3Engine uses.
                TsExtractor(
                    TsExtractor.MODE_SINGLE_PMT, extractorFlags, parserFactory, TimestampAdjuster(0),
                    readers(),
                    TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
                )
            } else {
                extractor
            }
        }
        return if (replaced) guarded else extractors
    }
}

/**
 * [HlsExtractorFactory] whose MPEG-TS extractor guards subtitle timestamps (see
 * [SubtitleClockPayloadReaderFactory]). The TS setup copies [DefaultHlsExtractorFactory] so live
 * channels behave as before; every other segment kind goes to it unchanged.
 */
@UnstableApi
internal class SubtitleClockHlsExtractorFactory(
    /** Second try for playlists that name only the video codec; see Media3Engine's HLS retry. */
    private val ignorePlaylistCodecs: Boolean = false,
    /** GitHub #221: streams without IDR frames; their I-frames count as keyframes (see Media3Engine's nonIdrHlsChannels). */
    private val allowNonIdrKeyframes: Boolean = false,
    /** Both fields of an interlaced picture as one input (WholePictures.kt), for decoders that need it. */
    private val joinFields: Boolean = false,
) : HlsExtractorFactory {

    private val fallback = if (allowNonIdrKeyframes) {
        DefaultHlsExtractorFactory(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES, true)
            .experimentalSetCodecsToParseWithinGopSampleDependencies(C.VIDEO_CODEC_FLAG_H264 or C.VIDEO_CODEC_FLAG_H265)
    } else DefaultHlsExtractorFactory()
    private var subtitleParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var parseSubtitlesDuringExtraction = false

    override fun createExtractor(
        uri: Uri,
        format: Format,
        muxedCaptionFormats: List<Format>?,
        timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: ExtractorInput,
        playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        val effectiveFormat = if (ignorePlaylistCodecs) format.buildUpon().setCodecs(null).build() else format
        val extractor = createTsExtractor(effectiveFormat, muxedCaptionFormats, timestampAdjuster)
        val isTs = try {
            sniffingExtractorInput.resetPeekPosition()
            extractor.sniff(sniffingExtractorInput)
        } catch (_: EOFException) {
            false
        } finally {
            sniffingExtractorInput.resetPeekPosition()
        }
        if (isTs) return ReusableTsChunkExtractor(extractor)
        // Not MPEG-TS (or too short to sniff): only TS carries the DVB subtitle clock, so Media3 decides.
        return fallback.createExtractor(uri, effectiveFormat, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId)
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): HlsExtractorFactory {
        this.subtitleParserFactory = subtitleParserFactory
        fallback.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction: Boolean): HlsExtractorFactory {
        this.parseSubtitlesDuringExtraction = parseSubtitlesDuringExtraction
        fallback.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): HlsExtractorFactory {
        fallback.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
        return this
    }

    override fun getOutputTextFormat(sourceFormat: Format): Format = fallback.getOutputTextFormat(sourceFormat)

    /** [DefaultHlsExtractorFactory]'s MPEG-TS setup, with the subtitle clock guard in the payload readers. */
    private fun createTsExtractor(format: Format, declaredCaptionFormats: List<Format>?, timestampAdjuster: TimestampAdjuster): TsExtractor {
        var flags = DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM
        if (allowNonIdrKeyframes) flags = flags or DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
        val captionFormats = if (declaredCaptionFormats != null) {
            // The playlist declares closed caption renditions: ignore the stream's descriptors.
            flags = flags or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS
            declaredCaptionFormats
        } else {
            // No declarations: expose a CEA-608 track pre-emptively, as DefaultHlsExtractorFactory does.
            listOf(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).build())
        }
        val codecs = format.codecs
        if (!TextUtils.isEmpty(codecs)) {
            // Streams declared in the TS but absent from the codecs attribute are ignored.
            if (!MimeTypes.containsCodecsCorrespondingToMimeType(codecs, MimeTypes.AUDIO_AAC)) {
                flags = flags or DefaultTsPayloadReaderFactory.FLAG_IGNORE_AAC_STREAM
            }
            if (!MimeTypes.containsCodecsCorrespondingToMimeType(codecs, MimeTypes.VIDEO_H264)) {
                flags = flags or DefaultTsPayloadReaderFactory.FLAG_IGNORE_H264_STREAM
            }
        }
        var extractorFlags = 0
        val parserFactory = if (parseSubtitlesDuringExtraction) {
            subtitleParserFactory
        } else {
            extractorFlags = extractorFlags or TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA
            SubtitleParser.Factory.UNSUPPORTED
        }
        return TsExtractor(
            TsExtractor.MODE_HLS, extractorFlags, parserFactory, timestampAdjuster,
            SubtitleClockPayloadReaderFactory(flags, captionFormats, wholePictures = joinFields, joinFields = joinFields),
            TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
        )
    }
}

/** A reusable MPEG-TS extractor as an HLS chunk extractor (Media3 reuses TS extractors across segments). */
@UnstableApi
private class ReusableTsChunkExtractor(private val extractor: TsExtractor) : HlsMediaChunkExtractor {

    private val positionHolder = PositionHolder()

    override fun init(extractorOutput: ExtractorOutput) = extractor.init(extractorOutput)

    override fun read(extractorInput: ExtractorInput): Boolean =
        extractor.read(extractorInput, positionHolder) == Extractor.RESULT_CONTINUE

    override fun isPackedAudioExtractor(): Boolean = false

    override fun isReusable(): Boolean = true

    override fun recreate(): HlsMediaChunkExtractor =
        throw IllegalStateException("A reusable TS extractor is never recreated")

    override fun onTruncatedSegmentParsed() = extractor.seek(0, 0)
}

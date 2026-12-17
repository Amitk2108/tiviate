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
 * (a Brazilian movie channel runs its subtitle PID ~1 h behind). Media3 trusts them, so the text
 * renderer sees every page as long past and shows it the moment it is read: subtitles early, in
 * bursts. ffmpeg clamps DVB subtitle PTS to the PCR for exactly this reason (mpegts.c,
 * fix_teletext_pts); this does the same against the stream's own clock.
 */
@UnstableApi
internal class SubtitleClockPayloadReaderFactory(
    flags: Int,
    subtitleFormats: List<Format>,
) : TsPayloadReader.Factory {

    private val delegate = DefaultTsPayloadReaderFactory(flags, subtitleFormats)

    /** One clock for every track of this extractor. */
    private val clock = StreamClock()

    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> = delegate.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? {
        val reader = delegate.createPayloadReader(streamType, esInfo) ?: return null
        val isSubtitle = streamType == TsStreamType.DVB_SUBTITLES || streamType == TsStreamType.DVB_TELETEXT
        return ClockFixingReader(reader, clock, isSubtitle)
    }

    /**
     * Forwards one reader. Samples of ordinary tracks feed [clock]; subtitle samples are moved onto
     * it when their PID runs on another clock: the error is measured once (a constant, as it is
     * another epoch, not a drift) and the whole subtitle timeline keeps its own spacing after it.
     */
    private class ClockFixingReader(
        private val reader: TsPayloadReader,
        private val clock: StreamClock,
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

        override fun seek() = reader.seek()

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

    /**
     * The stream's clock: the newest sample time of the ordinary tracks. Kept per extractor.
     * A subtitle PID hours off it is on another epoch; [fix] re-anchors it by the measured error.
     */
    private class StreamClock {
        private var latestUs = C.TIME_UNSET
        private var correctionUs = C.TIME_UNSET

        fun observe(timeUs: Long) {
            if (timeUs != C.TIME_UNSET && (latestUs == C.TIME_UNSET || timeUs > latestUs)) latestUs = timeUs
        }

        fun fix(timeUs: Long): Long {
            if (timeUs == C.TIME_UNSET || latestUs == C.TIME_UNSET) return timeUs
            if (correctionUs == C.TIME_UNSET) {
                correctionUs = if (kotlin.math.abs(timeUs - latestUs) > MAX_SKEW_US) latestUs - timeUs else 0L
            }
            return timeUs + correctionUs
        }
    }

    private companion object {
        /** A subtitle a moment before its picture is normal; hours before it is a broken clock. */
        const val MAX_SKEW_US = 10_000_000L
    }
}

/** Stream type numbers the payload readers switch on (TsExtractor exposes only the DVB subtitle one). */
private object TsStreamType {
    const val DVB_SUBTITLES = TsExtractor.TS_STREAM_TYPE_DVBSUBS

    /** DVB teletext, subtitles included; no Media3 constant exists for it. */
    const val DVB_TELETEXT = 0x56
}

/**
 * [HlsExtractorFactory] whose MPEG-TS extractor guards subtitle timestamps (see
 * [SubtitleClockPayloadReaderFactory]). The TS setup copies [DefaultHlsExtractorFactory] so live
 * channels behave as before; every other segment kind goes to it unchanged.
 */
@UnstableApi
internal class SubtitleClockHlsExtractorFactory : HlsExtractorFactory {

    private val fallback = DefaultHlsExtractorFactory()
    private var subtitleParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var parseSubtitlesDuringExtraction = true

    override fun createExtractor(
        uri: Uri,
        format: Format,
        muxedCaptionFormats: List<Format>?,
        timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: ExtractorInput,
        playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        val extractor = createTsExtractor(format, muxedCaptionFormats, timestampAdjuster)
        val isTs = try {
            extractor.sniff(sniffingExtractorInput)
        } catch (_: EOFException) {
            false
        } finally {
            sniffingExtractorInput.resetPeekPosition()
        }
        if (isTs) return ReusableTsChunkExtractor(extractor)
        return fallback.createExtractor(uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId)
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
        val captionFormats = if (declaredCaptionFormats != null) {
            // The playlist declares closed caption renditions: ignore the stream's descriptors.
            flags = flags or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS
            declaredCaptionFormats
        } else {
            emptyList()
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
            SubtitleClockPayloadReaderFactory(flags, captionFormats),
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

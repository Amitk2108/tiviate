package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import androidx.media3.container.ParsableNalUnitBitArray
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader

/**
 * Plain MPEG-TS links hand the decoder whole pictures.
 *
 * Media3's H.264 reader gives the decoder what lies between two boundaries as one input. On these links three things
 * then arrive in pieces. Reports 414, 438 and 490: at 24 to 30 fps that did no harm, and the channels that jerked were the
 * ones with the most pieces a second (a link, not yet a proven cause):
 *
 * - Tiviate has the reader find the pictures by itself, for streams without access unit delimiters. A stream that has
 *   them (every broadcast one) is then cut twice: each picture comes as two or three inputs, the first ones holding no
 *   picture at all, only the delimiter and the notes before it.
 * - A second field whose packet says no time is dropped (androidx/media#3515): half of every interlaced picture never
 *   arrives, and no decoder or buffer cures that.
 * - An interlaced picture sent as two fields comes as two inputs. That is how every player hands them over, and most
 *   decoders take it; one gave the pictures back out of order (GitHub #170).
 *
 * Here what comes before a picture is handed over with it, and a field without a time goes on at the time of its
 * picture's first field. With [joinFields] the two fields of a picture are one input: for a channel whose decoder gave
 * its pictures out of order (Media3Engine asks for it then). Whole pictures pass as they are.
 */
@UnstableApi
internal class WholePictureReaders(private val inner: TsPayloadReader.Factory, private val joinFields: Boolean = false) : TsPayloadReader.Factory {
    constructor(flags: Int, subtitleFormats: List<Format>, joinFields: Boolean = false) : this(DolbyGuardReaders(DefaultTsPayloadReaderFactory(flags, subtitleFormats)), joinFields)

    override fun createInitialPayloadReaders() = inner.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? {
        val reader = inner.createPayloadReader(streamType, esInfo) ?: return null
        return if (streamType == TsExtractor.TS_STREAM_TYPE_H264) WholePictureReader(reader, joinFields) else reader
    }
}

/**
 * One of Media3's readers, whose video goes through [WholePictures].
 * shortcut: at the end of a file Media3 has only its own readers hand over the last picture, so a recording ends one
 * picture early here; live channels have no end. Passing that on needs the extractor wrapped as well.
 */
@UnstableApi
internal class WholePictureReader(private val reader: TsPayloadReader, private val joinFields: Boolean = false) : TsPayloadReader {
    private var pictures: WholePictures? = null

    override fun init(timestampAdjuster: TimestampAdjuster, output: ExtractorOutput, idGenerator: TsPayloadReader.TrackIdGenerator) {
        reader.init(
            timestampAdjuster,
            object : ExtractorOutput {
                // Captions and the like go through as they are.
                override fun track(id: Int, type: Int): TrackOutput =
                    output.track(id, type).let { if (type == C.TRACK_TYPE_VIDEO) WholePictures(it, joinFields).also { p -> pictures = p } else it }

                override fun endTracks() = output.endTracks()

                override fun seekMap(seekMap: SeekMap) = output.seekMap(seekMap)
            },
            idGenerator,
        )
    }

    /** A seek, or packets missing from the stream: what was kept back belongs to what is gone. */
    override fun seek() {
        pictures?.forget()
        reader.seek()
    }

    override fun consume(data: ParsableByteArray, flags: Int) = reader.consume(data, flags)
}

/**
 * What the channel playing now sent its video decoder, for when pictures come out of order: whose fault it is.
 * shortcut: one for the app, as one player at a time plays through [SteadyVideoRenderer]; a second one needs its own.
 */
internal object SentPictures {
    /** Pictures went to the decoder. */
    @Volatile var seen = false
    /** Some came as two fields (told by [WholePictures], so on plain TS links only). */
    @Volatile var fields = false
    /** Others of an interlaced stream came whole: with [fields], the channel goes back and forth between the two. */
    @Volatile var wholes = false
    /** Some had an earlier time than the one sent before: the stream says that its pictures are to be put in order. */
    @Volatile var reordered = false
    private var lastUs = C.TIME_UNSET
    private var firstUs = Long.MAX_VALUE
    private var secondUs = Long.MAX_VALUE

    /** How long after the stream's first picture the next one is to be shown. */
    val firstGapMs: Long get() = if (secondUs == Long.MAX_VALUE) 0 else (secondUs - firstUs) / 1_000

    fun reset() { fields = false; wholes = false; newStream() }

    /** The decoder gets another stream, on the playback thread; [fields] may be known by then. */
    fun newStream() { seen = false; reordered = false; lastUs = C.TIME_UNSET; firstUs = Long.MAX_VALUE; secondUs = Long.MAX_VALUE }

    fun onPicture(timeUs: Long) {
        if (lastUs != C.TIME_UNSET && lastUs - timeUs in 1L until 1_000_000L) reordered = true
        lastUs = timeUs
        if (timeUs < firstUs) { secondUs = firstUs; firstUs = timeUs } else if (timeUs in firstUs + 1 until secondUs) secondUs = timeUs
        seen = true
    }

    /**
     * True when the times themselves are wrong: sent only rising, they come back out of order because the decoder put the
     * pictures in their right order. Every decoder does, so another one changes nothing.
     */
    val timesAreWrong get() = seen && !reordered
}

/**
 * Sits between the reader and the track. The reader writes the stream's bytes and then says where each piece ends;
 * a piece without a picture (and, with [joinFields], a first field) is kept back here until what it belongs with has come.
 */
@UnstableApi
internal class WholePictures(private val track: TrackOutput, private val joinFields: Boolean = false) : TrackOutput by track {

    /** What a piece holds: no picture, a whole one, or one field of [frame]. */
    private class Kind(val picture: Boolean, val frame: Int = -1, val bottom: Boolean = false) {
        val isField get() = frame >= 0
    }

    /** The stream from [base] on: everything not handed over yet. */
    private var bytes = ByteArray(64 * 1024)
    private var held = 0
    private var base = 0L
    private var written = 0L

    // The input being put together, as places in the stream. [start] < 0: nothing is kept back.
    private var start = -1L
    private var end = 0L
    private var timeUs = C.TIME_UNSET
    private var flags = 0
    private var crypto: TrackOutput.CryptoData? = null
    /** With [joinFields]: the first field in it, waiting for its other half, and where that field ends. */
    private var first: Kind? = null
    private var firstEnd = 0L
    /** Without: the field handed over last and its time, for an other half that comes without one. */
    private var last: Kind? = null
    private var lastTimeUs = C.TIME_UNSET
    /** The time of what came after the waiting field: theirs if the other half doesn't come. */
    private var nextTimeUs = C.TIME_UNSET

    private var sps: NalUnitUtil.SpsData? = null
    /** Bytes came in a way that can't be read along: everything then passes as the reader gives it. */
    private var blind = false

    override fun durationUs(durationUs: Long) = track.durationUs(durationUs)

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        blind = true
        return track.sampleData(input, length, allowEndOfInput, sampleDataPart)
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN) blind = true
        if (!blind) {
            // A stream in which no picture is ever found isn't kept for ever.
            if (held + length > MAX_HELD) forget()
            if (held + length > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, held + length))
            System.arraycopy(data.data, data.position, bytes, held, length)
            held += length
            written += length
        }
        track.sampleData(data, length, sampleDataPart)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        val pieceEnd = written - offset
        val pieceStart = pieceEnd - size
        if (blind || pieceStart < base) {
            forget()
            track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            return
        }
        val known = if (start >= 0) end else base
        // The reader hands over nothing that has no time, so what lies before this piece is such a part: a second field, or lost.
        if (pieceStart > known) untimed(known, pieceStart)
        timed(pieceStart, pieceEnd, timeUs, flags, cryptoData)
        // What has been handed over is let go.
        drop(if (start >= 0) start else pieceEnd)
    }

    private fun timed(from: Long, to: Long, pieceTimeUs: Long, pieceFlags: Int, pieceCrypto: TrackOutput.CryptoData?) {
        val kind = kindOf(from, to)
        val waiting = first
        if (!kind.picture) {
            // What comes before a picture: it goes with that picture.
            if (start < 0) { start = from; timeUs = pieceTimeUs; this.flags = 0; crypto = null } else if (waiting != null && nextTimeUs == C.TIME_UNSET) nextTimeUs = pieceTimeUs
            end = to
            return
        }
        if (waiting != null) {
            if (completes(waiting, kind)) {
                end = to
                handOver(end)
                return
            }
            // The other half didn't come: the field goes on alone, and what followed it belongs to this picture.
            val restTimeUs = nextTimeUs
            val rest = firstEnd
            handOver(firstEnd)
            if (rest < from) { start = rest; timeUs = restTimeUs }
        }
        if (start < 0) { start = from; timeUs = pieceTimeUs }
        if (timeUs == C.TIME_UNSET) timeUs = pieceTimeUs
        end = to
        this.flags = pieceFlags
        crypto = pieceCrypto
        if (kind.isField) SentPictures.fields = true
        if (kind.isField && joinFields) {
            first = kind
            firstEnd = to
            nextTimeUs = C.TIME_UNSET
        } else {
            val fieldTimeUs = timeUs
            handOver(end)
            last = kind.takeIf { it.isField }
            lastTimeUs = fieldTimeUs
        }
    }

    /**
     * A part the reader passed over for having no time. The other half of a field is taken in: with the waiting one, or
     * as an input of its own at that field's time. Anything else stays lost, as before.
     */
    private fun untimed(from: Long, to: Long) {
        val waiting = first
        val earlier = last
        if ((waiting != null || earlier != null) && picturesIn(from, to) == 1) {
            val kind = kindOf(from, to)
            if (waiting != null && completes(waiting, kind)) {
                end = to
                handOver(end)
                return
            }
            if (earlier != null && start < 0 && completes(earlier, kind)) {
                start = from
                timeUs = lastTimeUs
                flags = 0
                crypto = null
                handOver(to)
                return
            }
        }
        // A waiting field goes on alone; what was kept for a picture that is now lost goes with it.
        if (waiting != null) handOver(firstEnd)
        start = -1
        first = null
        last = null
    }

    private fun completes(waiting: Kind, kind: Kind) = kind.isField && kind.frame == waiting.frame && kind.bottom != waiting.bottom

    /** The input from [start] to [to] goes to the track. */
    private fun handOver(to: Long) {
        track.sampleMetadata(timeUs, flags, (to - start).toInt(), (written - to).toInt(), crypto)
        start = -1
        first = null
        last = null
        nextTimeUs = C.TIME_UNSET
    }

    /** Nothing kept back is still good: a seek, a hole in the stream, or bytes that couldn't be read along. */
    fun forget() {
        start = -1
        first = null
        last = null
        nextTimeUs = C.TIME_UNSET
        held = 0
        base = written
    }

    private fun drop(upTo: Long) {
        val n = (upTo - base).toInt()
        if (n <= 0) return
        System.arraycopy(bytes, n, bytes, 0, held - n)
        held -= n
        base = upTo
    }

    /** What the piece from [from] to [to] holds, by its first slice. Parameter sets on the way are noted. */
    private fun kindOf(from: Long, to: Long): Kind {
        val limit = (to - base).toInt()
        var i = (from - base).toInt()
        while (i + 3 < limit) {
            if (bytes[i].toInt() != 0 || bytes[i + 1].toInt() != 0 || bytes[i + 2].toInt() != 1) { i++; continue }
            when (bytes[i + 3].toInt() and 0x1F) {
                NAL_SPS -> sps = runCatching { NalUnitUtil.parseSpsNalUnit(bytes, i + 3, nextUnit(i + 3, limit)) }.getOrNull() ?: sps
                NAL_SLICE, NAL_SLICE_PART_A, NAL_IDR -> return slice(i + 4, limit)
                NAL_SLICE_PART_B, NAL_SLICE_PART_C -> return WHOLE
            }
            i += 3
        }
        return NOTHING
    }

    /** How many pictures start between [from] and [to]: slices that begin at a picture's first block. */
    private fun picturesIn(from: Long, to: Long): Int {
        val limit = (to - base).toInt()
        var i = (from - base).toInt()
        var count = 0
        while (i + 4 < limit) {
            if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0 && bytes[i + 2].toInt() == 1) {
                val type = bytes[i + 3].toInt() and 0x1F
                // first_mb_in_slice = 0 is written as a single 1 bit.
                if ((type == NAL_SLICE || type == NAL_SLICE_PART_A || type == NAL_IDR) && bytes[i + 4].toInt() and 0x80 != 0) count++
                i += 3
            }
            i++
        }
        return count
    }

    private fun nextUnit(from: Int, limit: Int): Int {
        var i = from
        while (i + 2 < limit) {
            if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0 && bytes[i + 2].toInt() == 1) return i
            i++
        }
        return limit
    }

    /** A slice's header says whether it is a field, and of which picture. How to read it is in the parameter set. */
    private fun slice(at: Int, limit: Int): Kind {
        // shortcut: the last parameter set seen is taken as the one in use; a stream that switches between several needs the picture's own.
        val s = sps ?: return WHOLE
        // Most channels aren't interlaced, and need no more of this.
        if (s.frameMbsOnlyFlag) return WHOLE
        val bits = ParsableNalUnitBitArray(bytes, at, minOf(limit, at + HEADER_BYTES))
        repeat(3) { // first_mb_in_slice, slice_type, pic_parameter_set_id
            if (!bits.canReadExpGolombCodedNum()) return WHOLE
            bits.readUnsignedExpGolombCodedInt()
        }
        if (s.separateColorPlaneFlag) { if (!bits.canReadBits(2)) return WHOLE; bits.skipBits(2) }
        if (!bits.canReadBits(s.frameNumLength + 2)) return WHOLE
        val frame = bits.readBits(s.frameNumLength)
        if (!bits.readBit()) { SentPictures.wholes = true; return WHOLE } // field_pic_flag
        return Kind(picture = true, frame = frame, bottom = bits.readBit())
    }

    private companion object {
        const val NAL_SLICE = 1
        const val NAL_SLICE_PART_A = 2
        const val NAL_SLICE_PART_B = 3
        const val NAL_SLICE_PART_C = 4
        const val NAL_IDR = 5
        const val NAL_SPS = 7
        /** More than the start of any slice header takes. */
        const val HEADER_BYTES = 32
        /** Several of the largest pictures. */
        const val MAX_HELD = 16 * 1024 * 1024
        val NOTHING = Kind(picture = false)
        val WHOLE = Kind(picture = true)
    }
}

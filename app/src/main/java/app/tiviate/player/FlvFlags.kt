package app.tiviate.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.flv.FlvExtractor
import androidx.media3.extractor.text.SubtitleParser

/**
 * GitHub #174 and report 308: live FLV streams played without sound. An FLV file's header says whether it has sound
 * and picture, and Media3 reads only what the header declares; many live servers write the header before they know,
 * then send sound anyway. When the first tags carry the AAC (or AVC) setup the header left out, the header is read
 * as if it said so. Only then: a track whose setup never comes would keep the stream from starting.
 */
@OptIn(UnstableApi::class)
internal class FlvFlagsFix(private val flv: Extractor) : Extractor {
    private var flags: Int? = null
    private var checked = false

    override fun sniff(input: ExtractorInput): Boolean = flv.sniff(input)

    override fun init(output: ExtractorOutput) = flv.init(StartAtZero(output))

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!checked && input.position == 0L) {
            flags = FlvTags.missingFlags(input)
            checked = true
            flags?.let { app.tiviate.data.EventLog.note("Player", "FLV: the header leaves out the ${if (it and FlvTags.AUDIO != 0) "sound" else "picture"} it carries: read anyway") }
            // GitHub #174: Media3 reads FLV pictures in H.264 only; a stream in another format failed without saying which.
            FlvTags.videoFormat(input)?.takeIf { it != "H.264" }?.let { app.tiviate.data.EventLog.note("Player", "FLV: the picture is $it, which the player reads in FLV only as H.264") }
        }
        val f = flags ?: return flv.read(input, seekPosition)
        return flv.read(FlagsInput(input, f), seekPosition)
    }

    override fun seek(position: Long, timeUs: Long) = flv.seek(position, timeUs)

    override fun release() = flv.release()

    /**
     * GitHub #174 (zzq12345, Phoenix TV): a live FLV whose first frame is stamped hours in (38 there) and whose header gives
     * a duration never showed a picture, the player waiting for that time. Frames move back so it starts at zero, when the
     * first one comes over [LATE_US] in and the stream can't seek; files that start at zero are left as they are.
     */
    internal class StartAtZero(private val output: ExtractorOutput) : ExtractorOutput by output {
        private var seekable = false
        private var shiftUs = androidx.media3.common.C.TIME_UNSET

        override fun seekMap(seekMap: androidx.media3.extractor.SeekMap) {
            seekable = seekMap.isSeekable
            output.seekMap(seekMap)
        }

        override fun track(id: Int, type: Int): androidx.media3.extractor.TrackOutput {
            val track = output.track(id, type)
            return object : androidx.media3.extractor.TrackOutput by track {
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: androidx.media3.extractor.TrackOutput.CryptoData?) {
                    if (shiftUs == androidx.media3.common.C.TIME_UNSET) shiftUs = if (!seekable && timeUs > LATE_US) timeUs else 0
                    track.sampleMetadata(timeUs - shiftUs, flags, size, offset, cryptoData)
                }
            }
        }

        companion object {
            const val LATE_US = 10_000_000L
        }
    }

    /** The stream as read, with [add] set in the header's flags byte. */
    private class FlagsInput(input: ExtractorInput, private val add: Int) : ForwardingExtractorInput(input) {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val at = position
            return super.read(buffer, offset, length).also { patch(buffer, offset, at, it) }
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            val at = position
            return super.readFully(target, offset, length, allowEndOfInput).also { if (it) patch(target, offset, at, length) }
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int) {
            readFully(target, offset, length, false)
        }

        override fun peek(target: ByteArray, offset: Int, length: Int): Int {
            val at = peekPosition
            return super.peek(target, offset, length).also { patch(target, offset, at, it) }
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            val at = peekPosition
            return super.peekFully(target, offset, length, allowEndOfInput).also { if (it) patch(target, offset, at, length) }
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int) {
            peekFully(target, offset, length, false)
        }

        private fun patch(buffer: ByteArray, offset: Int, start: Long, count: Int) {
            if (count > 0 && FlvTags.FLAGS_AT in start until start + count) {
                val i = offset + (FlvTags.FLAGS_AT - start).toInt()
                buffer[i] = (buffer[i].toInt() or add).toByte()
            }
        }
    }
}

internal object FlvTags {
    const val FLAGS_AT = 4L
    const val AUDIO = 0x04
    const val VIDEO = 0x01
    private const val MAX_TAGS = 24
    private const val MAX_BYTES = 2 * 1024 * 1024

    /** The first video tag's format ("H.264", "H.265 (codec 12)", or an enhanced FLV's FourCC), or null. Peeks only. */
    fun videoFormat(input: ExtractorInput): String? {
        try {
            val header = ByteArray(9)
            if (!input.peekFully(header, 0, 9, true)) return null
            val dataOffset = ((header[5].toInt() and 0xFF) shl 24) or ((header[6].toInt() and 0xFF) shl 16) or
                ((header[7].toInt() and 0xFF) shl 8) or (header[8].toInt() and 0xFF)
            if (dataOffset < 9 || dataOffset > 1024 || !input.advancePeekPosition(dataOffset - 9 + 4, true)) return null
            val tag = ByteArray(16)
            var bytes = 0
            for (i in 0 until MAX_TAGS) {
                if (!input.peekFully(tag, 0, 11, true)) return null
                val type = tag[0].toInt() and 0x1F
                val size = ((tag[1].toInt() and 0xFF) shl 16) or ((tag[2].toInt() and 0xFF) shl 8) or (tag[3].toInt() and 0xFF)
                if (type == 9 && size >= 5) {
                    if (!input.peekFully(tag, 11, 5, true)) return null
                    val first = tag[11].toInt() and 0xFF
                    // Enhanced FLV: the top bit set, then a FourCC ("hvc1", "av01", "vp09").
                    if (first and 0x80 != 0) return String(tag, 12, 4, Charsets.US_ASCII)
                    return when (val codec = first and 0x0F) { 7 -> "H.264"; 12 -> "H.265 (codec 12)"; else -> "codec $codec" }
                }
                bytes += 11 + size + 4
                if (bytes > MAX_BYTES || !input.advancePeekPosition(size + 4, true)) return null
            }
            return null
        } finally {
            input.resetPeekPosition()
        }
    }

    /**
     * The flags the header leaves out although the first tags carry that track's setup (AAC or AVC sequence header),
     * or null. Peeks only: the input is read from the start afterwards as before.
     */
    fun missingFlags(input: ExtractorInput): Int? {
        try {
            val header = ByteArray(9)
            if (!input.peekFully(header, 0, 9, true)) return null
            val declared = header[4].toInt()
            if ((declared and (AUDIO or VIDEO)) == (AUDIO or VIDEO)) return null
            val dataOffset = ((header[5].toInt() and 0xFF) shl 24) or ((header[6].toInt() and 0xFF) shl 16) or
                ((header[7].toInt() and 0xFF) shl 8) or (header[8].toInt() and 0xFF)
            if (dataOffset < 9 || dataOffset > 1024) return null
            // To the first tag: past any extra header bytes and PreviousTagSize0.
            if (!input.advancePeekPosition(dataOffset - 9 + 4, true)) return null
            val both = AUDIO or VIDEO
            var found = 0
            var bytes = 0
            val tag = ByteArray(13)
            for (i in 0 until MAX_TAGS) {
                if (!input.peekFully(tag, 0, 11, true)) break
                val type = tag[0].toInt() and 0x1F
                val size = ((tag[1].toInt() and 0xFF) shl 16) or ((tag[2].toInt() and 0xFF) shl 8) or (tag[3].toInt() and 0xFF)
                var read = 0
                if (size >= 2 && (type == 8 || type == 9)) {
                    if (!input.peekFully(tag, 11, 2, true)) break
                    read = 2
                    val first = tag[11].toInt() and 0xFF
                    val setup = tag[12].toInt() == 0 // AACPacketType / AVCPacketType 0: the sequence header
                    if (type == 8 && (first shr 4) == 10 && setup) found = found or AUDIO
                    if (type == 9 && (first and 0x0F) == 7 && setup) found = found or VIDEO
                }
                if (((found or declared) and both) == both) break // all there now
                bytes += 11 + size + 4
                if (bytes > MAX_BYTES || !input.advancePeekPosition(size - read + 4, true)) break
            }
            val missing = found and declared.inv() and both
            return missing.takeIf { it != 0 }
        } finally {
            input.resetPeekPosition()
        }
    }
}

/** Media3's extractors, with FLV's read through [FlvFlagsFix]; every setting passed on to [inner]. */
@OptIn(UnstableApi::class)
internal class FlvFixingExtractors(private val inner: ExtractorsFactory) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = fix(inner.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        fix(inner.createExtractors(uri, responseHeaders))

    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory =
        apply { inner.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled) }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory =
        apply { inner.setSubtitleParserFactory(subtitleParserFactory) }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory =
        apply { inner.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies) }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory =
        apply { inner.setParseHagcMetadata(parseHagcMetadata) }

    private fun fix(extractors: Array<Extractor>): Array<Extractor> =
        Array(extractors.size) { i -> extractors[i].let { if (it is FlvExtractor) FlvFlagsFix(it) else it } }
}

package app.tiviate.player

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flv.FlvExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** GitHub #174 / report 308: live FLV whose header says "picture only" but which carries AAC sound. */
@RunWith(RobolectricTestRunner::class)
class FlvFlagsTest {
    @Test
    fun theSoundTheHeaderLeavesOutIsFound() {
        assertEquals(FlvTags.AUDIO, FlvTags.missingFlags(input(flv(flags = 0x01, aacSetup = true))))
    }

    @Test
    fun aHeaderThatDeclaresBothIsLeftAlone() {
        assertNull(FlvTags.missingFlags(input(flv(flags = 0x05, aacSetup = true))))
    }

    @Test
    fun soundWithoutItsSetupIsLeftAlone() {
        // The track would never get a format and the stream would never start: worse than no sound.
        assertNull(FlvTags.missingFlags(input(flv(flags = 0x01, aacSetup = false))))
    }

    @Test
    fun media3SkipsTheSoundAndTheFixReadsIt() {
        assertEquals(emptyList<String>(), audioFormats(FlvExtractor(), flv(flags = 0x01, aacSetup = true)))
        assertEquals(listOf(MimeTypes.AUDIO_AAC), audioFormats(FlvFlagsFix(FlvExtractor()), flv(flags = 0x01, aacSetup = true)))
    }

    @Test
    fun aGoodStreamReadsTheSameThroughTheFix() {
        assertEquals(listOf(MimeTypes.AUDIO_AAC), audioFormats(FlvFlagsFix(FlvExtractor()), flv(flags = 0x05, aacSetup = true)))
    }

    /** GitHub #174 (zzq12345): a live stream stamped 38 hours in, its header giving a duration, starts at zero through the fix. */
    @Test
    fun aStreamStampedHoursInStartsAtZero() {
        val late = 38 * 3_600_000 // ms
        val withDuration = flv(flags = 0x05, aacSetup = true, startMs = late, durationS = 7200.0)
        assertEquals("Media3 alone keeps the stamp", late * 1000L, audioTimes(FlvExtractor(), withDuration).first())
        val fixed = audioTimes(FlvFlagsFix(FlvExtractor()), withDuration)
        assertEquals(0L, fixed.first())
        assertEquals("the next frame keeps its distance", 23_000L, fixed.last() - fixed.first())
        // Without a duration Media3 starts it at zero itself, and a stream from zero is left alone.
        assertEquals(0L, audioTimes(FlvFlagsFix(FlvExtractor()), flv(flags = 0x05, aacSetup = true, startMs = late)).first())
        assertEquals(listOf(0L, 23_000L), audioTimes(FlvFlagsFix(FlvExtractor()), flv(flags = 0x05, aacSetup = true, durationS = 60.0)))
    }

    private fun audioTimes(extractor: Extractor, bytes: ByteArray): List<Long> {
        val output = Output()
        extractor.init(output)
        val input = input(bytes)
        val holder = PositionHolder()
        @Suppress("ControlFlowWithEmptyBody")
        while (extractor.read(input, holder) == Extractor.RESULT_CONTINUE) {}
        return output.audioTimes
    }

    private fun audioFormats(extractor: Extractor, bytes: ByteArray): List<String> {
        val output = Output()
        extractor.init(output)
        val input = input(bytes)
        val holder = PositionHolder()
        @Suppress("ControlFlowWithEmptyBody")
        while (extractor.read(input, holder) == Extractor.RESULT_CONTINUE) {}
        return output.audio.mapNotNull { it.sampleMimeType }
    }

    private fun input(bytes: ByteArray): DefaultExtractorInput {
        var at = 0
        val reader = DataReader { buffer, offset, length ->
            if (at >= bytes.size) C.RESULT_END_OF_INPUT
            else minOf(length, bytes.size - at).also { n -> System.arraycopy(bytes, at, buffer, offset, n); at += n }
        }
        return DefaultExtractorInput(reader, 0, C.LENGTH_UNSET.toLong())
    }

    /**
     * An FLV: header with [flags], (an onMetaData giving [durationS]), a video tag that isn't a setup, then the AAC setup
     * (or not) and two AAC frames; the tags are stamped from [startMs].
     */
    private fun flv(flags: Int, aacSetup: Boolean, startMs: Int = 0, durationS: Double? = null): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1, flags.toByte(), 0, 0, 0, 9))
        out.write(byteArrayOf(0, 0, 0, 0))
        fun tag(type: Int, data: ByteArray, ms: Int) {
            val size = data.size
            out.write(byteArrayOf(type.toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte(), (ms shr 16).toByte(), (ms shr 8).toByte(), ms.toByte(), (ms ushr 24).toByte(), 0, 0, 0))
            out.write(data)
            val total = 11 + size
            out.write(byteArrayOf((total shr 24).toByte(), (total shr 16).toByte(), (total shr 8).toByte(), total.toByte()))
        }
        durationS?.let { d ->
            // onMetaData: an AMF0 string, then an ECMA array holding "duration" as a number.
            val meta = java.io.ByteArrayOutputStream()
            fun str(s: String) { meta.write(byteArrayOf((s.length shr 8).toByte(), s.length.toByte())); meta.write(s.toByteArray()) }
            meta.write(2); str("onMetaData")
            meta.write(byteArrayOf(8, 0, 0, 0, 1)); str("duration"); meta.write(0)
            meta.write(java.nio.ByteBuffer.allocate(8).putDouble(d).array())
            meta.write(byteArrayOf(0, 0, 9))
            tag(18, meta.toByteArray(), startMs)
        }
        tag(9, byteArrayOf(0x27, 1, 0, 0, 0, 0, 0, 0, 1, 0x41), startMs) // AVC NAL unit (inter frame), no setup
        if (aacSetup) tag(8, byteArrayOf(0xAF.toByte(), 0, 0x12, 0x10), startMs) // AAC LC, 44.1 kHz, stereo
        tag(8, byteArrayOf(0xAF.toByte(), 1, 0x21, 0x10, 0x04, 0x60, 0x8C.toByte(), 0x1C), startMs)
        tag(8, byteArrayOf(0xAF.toByte(), 1, 0x21, 0x10, 0x04, 0x60, 0x8C.toByte(), 0x1C), startMs + 23)
        return out.toByteArray()
    }

    private class Output : ExtractorOutput {
        val audio = mutableListOf<Format>()
        val audioTimes = mutableListOf<Long>()
        override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
            override fun format(format: Format) { if (type == C.TRACK_TYPE_AUDIO) audio += format }
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
                input.read(ByteArray(length), 0, length)
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { if (type == C.TRACK_TYPE_AUDIO) audioTimes += timeUs }
        }
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) {}
    }
}

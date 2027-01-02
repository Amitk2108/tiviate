package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.H264Reader
import androidx.media3.extractor.ts.SeiReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What Media3's own H.264 reader hands the decoder from a plain MPEG-TS link, with and without [WholePictureReader].
 * The streams are made here: real parameter sets and slice headers around stand-in picture data, which is all the
 * reader looks at.
 */
@RunWith(AndroidJUnit4::class)
class WholePicturesTest {

    // ---- the stream ----

    private class Bits {
        private val out = ByteArrayOutputStream()
        private var cur = 0
        private var n = 0
        fun bit(b: Int) { cur = (cur shl 1) or b; if (++n == 8) { out.write(cur); cur = 0; n = 0 } }
        fun u(bits: Int, value: Int) { for (i in bits - 1 downTo 0) bit((value shr i) and 1) }
        fun ue(v: Int) { val x = v + 1; val len = 32 - Integer.numberOfLeadingZeros(x); repeat(len - 1) { bit(0) }; u(len, x) }
        fun se(v: Int) = ue(if (v <= 0) -2 * v else 2 * v - 1)
        fun bytes(): ByteArray { bit(1); while (n != 0) bit(0); return out.toByteArray() }
    }

    /** A unit behind its start code, with the bytes that keep a start code from showing up inside it. */
    private fun nal(header: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(0); o.write(0); o.write(1); o.write(header)
        var zeros = 0
        for (b in body) {
            val v = b.toInt() and 0xFF
            if (zeros >= 2 && v <= 3) { o.write(3); zeros = 0 }
            o.write(v)
            zeros = if (v == 0) zeros + 1 else 0
        }
        return o.toByteArray()
    }

    private fun sps(interlaced: Boolean) = nal(
        0x67,
        Bits().apply {
            u(8, 66); u(8, 0xC0); u(8, 30) // baseline, level 3.0
            ue(0) // id
            ue(0) // frame numbers of 4 bits
            ue(0); ue(0) // picture order count type 0, 4 bits
            ue(1); bit(0)
            ue(19) // 320 wide
            ue(if (interlaced) 7 else 14) // 240 high
            bit(if (interlaced) 0 else 1) // frame_mbs_only_flag
            if (interlaced) bit(0)
            bit(1); bit(0); bit(0)
        }.bytes(),
    )

    private fun pps() = nal(0x68, Bits().apply { ue(0); ue(0); bit(0); bit(0); ue(0); ue(0); ue(0); bit(0); u(2, 0); se(0); se(0); se(0); bit(0); bit(0); bit(0) }.bytes())
    private fun aud() = nal(0x09, byteArrayOf(0xF0.toByte()))
    private fun sei() = nal(0x06, byteArrayOf(0x01, 0x01, 0x80.toByte(), 0x80.toByte()))

    /** One slice. [field]: -1 a whole frame, 0 the top field, 1 the bottom one. [firstMb] above 0: a later slice of the same picture. */
    private fun slice(key: Boolean, frameNum: Int, field: Int = -1, firstMb: Int = 0, idr: Boolean = false) = nal(
        (if (key) 0x60 else 0x40) or (if (idr) 5 else 1),
        Bits().apply {
            ue(firstMb)
            ue(if (key) 7 else 5)
            ue(0)
            u(4, frameNum and 15)
            if (field >= 0) { bit(1); bit(field) }
            if (idr) ue(0)
            u(4, (2 * frameNum + maxOf(field, 0)) and 15)
            repeat(300) { u(8, 0xA5) } // stand-in picture data, longer than one TS packet
        }.bytes(),
    )

    private class Packet(val timeUs: Long, val bytes: ByteArray)

    // ---- what comes out ----

    private class Sample(val timeUs: Long, val key: Boolean, val bytes: ByteArray) {
        /** The units in it, by kind: "AUD+SEI+slice". */
        val units: String
            get() = buildList {
                var i = 0
                while (i + 3 < bytes.size) {
                    if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0 && bytes[i + 2].toInt() == 1) {
                        add(when (bytes[i + 3].toInt() and 0x1F) { 9 -> "AUD"; 7 -> "SPS"; 8 -> "PPS"; 6 -> "SEI"; 5 -> "IDR"; 1 -> "slice"; else -> "?" })
                        i += 3
                    }
                    i++
                }
            }.joinToString("+")

        override fun toString() = "$timeUs${if (key) " key" else ""} $units"
    }

    private class Recorder : TrackOutput {
        val all = ByteArrayOutputStream()
        val samples = ArrayList<Sample>()
        override fun format(format: Format) = Unit
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = throw UnsupportedOperationException()
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val part = ByteArray(length)
            data.readBytes(part, 0, length)
            all.write(part)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val a = all.toByteArray()
            samples += Sample(timeUs, flags and C.BUFFER_FLAG_KEY_FRAME != 0, a.copyOfRange(a.size - offset - size, a.size - offset))
        }
    }

    /** Media3's reader as the TS extractor drives it, a TS packet's worth at a time. */
    private class Reading(detectAccessUnits: Boolean, whole: Boolean, joinFields: Boolean = false) {
        private val h264 = H264Reader(SeiReader(emptyList(), "video/mp2t"), true, detectAccessUnits, "video/mp2t")
        private val plain = object : TsPayloadReader {
            override fun init(timestampAdjuster: TimestampAdjuster, extractorOutput: ExtractorOutput, idGenerator: TsPayloadReader.TrackIdGenerator) =
                h264.createTracks(extractorOutput, idGenerator)
            override fun seek() = h264.seek()
            override fun consume(data: ParsableByteArray, flags: Int) = h264.consume(data)
        }
        val reader: TsPayloadReader = if (whole) WholePictureReader(plain, joinFields) else plain
        private val video = Recorder()
        val samples get() = video.samples

        init {
            reader.init(
                TimestampAdjuster(0),
                object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput = if (type == C.TRACK_TYPE_VIDEO) video else Recorder()
                    override fun endTracks() = Unit
                    override fun seekMap(seekMap: SeekMap) = Unit
                },
                TsPayloadReader.TrackIdGenerator(1, 256),
            )
        }

        fun feed(packets: List<Packet>) = apply {
            for (p in packets) {
                h264.packetStarted(p.timeUs, TsPayloadReader.FLAG_DATA_ALIGNMENT_INDICATOR)
                var at = 0
                while (at < p.bytes.size) {
                    val n = minOf(184, p.bytes.size - at)
                    reader.consume(ParsableByteArray(p.bytes.copyOfRange(at, at + n)), 0)
                    at += n
                }
            }
        }
    }

    private fun read(packets: List<Packet>, detectAccessUnits: Boolean = true, whole: Boolean = true, joinFields: Boolean = false) =
        Reading(detectAccessUnits, whole, joinFields).feed(packets).samples.map { it.toString() }

    /** Whole frames, 50 a second, a key picture every 25, each in its own packet behind a delimiter. */
    private fun progressive(pictures: Int, slices: Int = 1, delimiters: Boolean = true) = (0 until pictures).map { i ->
        val key = i % 25 == 0
        val head = (if (delimiters) aud() else ByteArray(0)) + (if (key) sps(false) + pps() else ByteArray(0)) + sei()
        Packet(i * 20_000L, head + (0 until slices).map { slice(key, i, firstMb = it * 75, idr = i == 0) }.reduce { a, b -> a + b })
    }

    /** Interlaced, 25 frames a second, every field in its own packet (GitHub #170). [times]: which fields say when they are due. */
    private fun fields(frames: Int, times: (frame: Int, field: Int) -> Long = { frame, field -> frame * 40_000L + field * 20_000L }) =
        (0 until frames).flatMap { f ->
            val key = f % 12 == 0
            listOf(
                Packet(times(f, 0), aud() + (if (key) sps(true) + pps() else ByteArray(0)) + sei() + slice(key, f, field = 0)),
                Packet(times(f, 1), aud() + sei() + slice(false, f, field = 1)),
            )
        }

    // ---- the tests ----

    @Test
    fun theReaderAloneCutsEveryPictureInPieces() {
        // Why this is here: what Tiviate gave the decoder until now. Three inputs for a picture, two of them without one.
        val got = read(progressive(3), whole = false)
        assertEquals(listOf("0 AUD+SPS+PPS+SEI", "0 key IDR", "20000 AUD", "20000 SEI", "20000 slice", "40000 AUD"), got)
    }

    @Test
    fun aPictureBehindADelimiterIsOneInput() {
        val stream = progressive(60)
        val got = read(stream)
        // The last picture ends only when the next one starts, with or without this.
        assertEquals(59, got.size)
        assertEquals("0 key AUD+SPS+PPS+SEI+IDR", got[0])
        assertEquals("20000 AUD+SEI+slice", got[1])
        assertEquals("500000 key AUD+SPS+PPS+SEI+slice", got[25])
        // The same as Media3 gives a stream with delimiters when it isn't asked to find the pictures itself.
        assertEquals(read(stream, detectAccessUnits = false, whole = false), got)
    }

    @Test
    fun aPictureOfSeveralSlicesIsOneInput() {
        val stream = progressive(30, slices = 4)
        val got = read(stream)
        assertEquals("20000 AUD+SEI+slice+slice+slice+slice", got[1])
        assertEquals(read(stream, detectAccessUnits = false, whole = false), got)
    }

    @Test
    fun aStreamWithoutDelimitersStillPlays() {
        val stream = progressive(30, delimiters = false)
        assertEquals("the reader finds nothing in it when not asked to", emptyList<String>(), read(stream, detectAccessUnits = false, whole = false))
        // Asked to, it cuts off the notes before each picture as inputs of their own here too.
        assertEquals(listOf("0 key IDR", "20000 SEI", "20000 slice"), read(stream.take(3), whole = false))
        val got = read(stream)
        assertEquals(29, got.size)
        assertEquals("0 key IDR", got[0])
        assertEquals("20000 SEI+slice", got[1])
        assertEquals("500000 key SPS+PPS+SEI+slice", got[25])
    }

    @Test
    fun theFieldsOfAPictureStayTwoInputsAsEveryPlayerGivesThem() {
        val stream = fields(30)
        val got = read(stream)
        assertEquals(listOf("0 key AUD+SPS+PPS+SEI+slice", "20000 AUD+SEI+slice", "40000 AUD+SEI+slice", "60000 AUD+SEI+slice"), got.take(4))
        assertEquals("the same as Media3 not asked to find the pictures", read(stream, detectAccessUnits = false, whole = false), got)
    }

    @Test
    fun aSecondFieldWithoutATimeIsNotLost() {
        // androidx/media#3515: only the first field's packet says when the picture is due.
        val stream = fields(30) { frame, field -> if (field == 0) frame * 40_000L else C.TIME_UNSET }
        val alone = read(stream, detectAccessUnits = false, whole = false)
        assertEquals("Media3 alone drops every second field", listOf("0 key AUD+SPS+PPS+SEI+slice", "40000 AUD+SEI+slice", "80000 AUD+SEI+slice"), alone.take(3))
        // Here it goes on at the time of its picture's first field, as two fields sent in one packet do.
        val got = read(stream)
        assertEquals(listOf("0 key AUD+SPS+PPS+SEI+slice", "0 AUD+SEI+slice", "40000 AUD+SEI+slice", "40000 AUD+SEI+slice", "80000 AUD+SEI+slice"), got.take(5))
        assertEquals(59, got.size)
    }

    @Test
    fun forADecoderThatNeedsItTheTwoFieldsAreOneInput() {
        // GitHub #170: a decoder that gave the fields back out of order.
        val got = read(fields(30), joinFields = true)
        assertEquals(29, got.size)
        assertEquals("0 key AUD+SPS+PPS+SEI+slice+AUD+SEI+slice", got[0])
        assertEquals("40000 AUD+SEI+slice+AUD+SEI+slice", got[1])
        assertEquals("480000 key AUD+SPS+PPS+SEI+slice+AUD+SEI+slice", got[12])
        // Also when only the first field says when it is due.
        assertEquals(got, read(fields(30) { frame, field -> if (field == 0) frame * 40_000L else C.TIME_UNSET }, joinFields = true))
    }

    @Test
    fun anInterlacedPictureIsToldByItsFormat() {
        fun format(interlaced: Boolean, zero: Boolean = false) = Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_H264)
            .setInitializationData(listOf((if (zero) byteArrayOf(0) else ByteArray(0)) + sps(interlaced))).build()
        assertTrue(interlacedH264(format(true)))
        assertTrue("a start code of four bytes", interlacedH264(format(true, zero = true)))
        assertTrue(!interlacedH264(format(false)))
        assertTrue("nothing known yet", !interlacedH264(Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_H264).build()))
    }

    @Test
    fun aFieldWhoseOtherHalfIsMissingGoesOnAlone() {
        val stream = fields(6).toMutableList().apply { removeAt(3) } // the second field of the second picture
        val got = read(stream, joinFields = true)
        assertEquals(
            listOf(
                "0 key AUD+SPS+PPS+SEI+slice+AUD+SEI+slice", "40000 AUD+SEI+slice", "80000 AUD+SEI+slice+AUD+SEI+slice",
                "120000 AUD+SEI+slice+AUD+SEI+slice", "160000 AUD+SEI+slice+AUD+SEI+slice",
            ),
            got,
        )
    }

    @Test
    fun wholeFramesOfAnInterlacedChannelAreLeftAlone() {
        // Interlaced channels send many pictures whole (MBAFF); only the split ones are put together.
        // A whole frame of an interlaced stream says so in its slices: field_pic_flag = 0.
        val frames = (0 until 20).map { i -> Packet(i * 40_000L, aud() + (if (i == 0) sps(true) + pps() else ByteArray(0)) + sei() + frameOfInterlaced(i == 0, i)) }
        val got = read(frames)
        assertEquals(19, got.size)
        assertEquals("40000 AUD+SEI+slice", got[1])
    }

    /** Discussion #208: a channel that changes between the two is told apart from one that always sends the same. */
    @Test
    fun whatAChannelSendsIsNoted() {
        fun sent(packets: List<Packet>): Pair<Boolean, Boolean> { SentPictures.reset(); read(packets); return SentPictures.fields to SentPictures.wholes }
        val whole = (0 until 20).map { i -> Packet(i * 40_000L, aud() + (if (i == 0) sps(true) + pps() else ByteArray(0)) + sei() + frameOfInterlaced(i == 0, i)) }
        assertEquals("not interlaced", false to false, sent(progressive(10)))
        assertEquals("fields only", true to false, sent(fields(10)))
        assertEquals("whole only", false to true, sent(whole))
        assertEquals("both", true to true, sent(fields(10) + whole.map { Packet(it.timeUs + 400_000, it.bytes) }))
    }

    private fun frameOfInterlaced(key: Boolean, frameNum: Int) = nal(
        (if (key) 0x60 else 0x40) or 1,
        Bits().apply { ue(0); ue(if (key) 7 else 5); ue(0); u(4, frameNum and 15); bit(0); u(4, (2 * frameNum) and 15); repeat(300) { u(8, 0xA5) } }.bytes(),
    )

    /** A whole TS file through Media3's extractor with [readers]: the video inputs, each with its size. */
    private fun readFile(file: java.io.File, readers: TsPayloadReader.Factory): List<String> {
        val bytes = file.readBytes()
        val video = Recorder()
        val extractor = TsExtractor(
            TsExtractor.MODE_SINGLE_PMT, TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA, SubtitleParser.Factory.UNSUPPORTED, TimestampAdjuster(0), readers,
            TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
        )
        extractor.init(
            object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = if (type == C.TRACK_TYPE_VIDEO) video else Recorder()
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) = Unit
            },
        )
        var at = 0
        val source = DataReader { buffer, offset, length ->
            if (at >= bytes.size) C.RESULT_END_OF_INPUT else minOf(length, bytes.size - at).also { n -> System.arraycopy(bytes, at, buffer, offset, n); at += n }
        }
        val input = DefaultExtractorInput(source, 0, C.LENGTH_UNSET.toLong())
        val position = PositionHolder()
        while (extractor.read(input, position) == Extractor.RESULT_CONTINUE) Unit
        return video.samples.map { "$it (${it.bytes.size})" }
    }

    @Test
    fun realStreamsComeOutAsAPlayerWithoutTiviatesFlagGivesThem() {
        // Two streams from a real encoder (the device tests' own): a small progressive one and a Full HD interlaced one.
        val flags = DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
        for (name in listOf("two-audio.ts", "fhd-mp2.ts")) {
            val file = java.io.File("src/androidTest/assets/fixture/live/$name")
            assumeTrue("$file is there", file.exists())
            val stock = readFile(file, DefaultTsPayloadReaderFactory(flags))
            val before = readFile(file, DefaultTsPayloadReaderFactory(flags or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS))
            val now = readFile(file, WholePictureReaders(flags or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS, emptyList()))
            assertTrue("$name has pictures", stock.size > 50)
            assertTrue("$name: Tiviate's flag alone cut ${stock.size} pictures into ${before.size} inputs", before.size > stock.size)
            // A file's very last picture is handed over by Media3 only to readers of its own kind: it is left out here.
            val want = stock.dropLast(1)
            // Not the lists themselves in the message: they are hundreds of lines.
            val differs = (0 until maxOf(want.size, now.size)).firstOrNull { want.getOrNull(it) != now.getOrNull(it) }
            assertEquals("$name: ${want.size} inputs, the first that differs is $differs", differs?.let { want.getOrNull(it) }, differs?.let { now.getOrNull(it) })
        }
    }

    @Test
    fun aSeekForgetsWhatWasKeptBack() {
        val reading = Reading(detectAccessUnits = true, whole = true, joinFields = true)
        // A first field is waiting for its other half when the viewer goes elsewhere.
        reading.feed(fields(3).take(5))
        val before = reading.samples.size
        reading.reader.seek()
        reading.feed(fields(4))
        val after = reading.samples.drop(before).map { it.toString() }
        assertEquals(listOf("0 key AUD+SPS+PPS+SEI+slice+AUD+SEI+slice", "40000 AUD+SEI+slice+AUD+SEI+slice", "80000 AUD+SEI+slice+AUD+SEI+slice"), after)
    }
}

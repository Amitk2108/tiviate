package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsPayloadReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reports 644, 649, 663, 678: channels whose sound comes with holes in it, or damaged. */
@RunWith(AndroidJUnit4::class)
class SteadySoundTest {
    /** What Media3's sink was given: the time in ms and the length in ms; [refuse] makes it take that many buffers later. */
    private val given = mutableListOf<Pair<Long, Long>>()
    private var refuse = 0
    private val holes = mutableListOf<Long>()
    private val media3 = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
        if (method.name != "handleBuffer") return@newProxyInstance null
        if (refuse > 0) { refuse--; return@newProxyInstance false }
        val buffer = args[0] as ByteBuffer
        given += (args[1] as Long) / 1_000 to buffer.remaining() / BYTES_PER_MS
        buffer.position(buffer.limit())
        true
    } as AudioSink
    private val sink = SteadySoundSink(media3) { holes += it / 1_000 }

    private fun configure(mime: String = MimeTypes.AUDIO_RAW) = sink.configure(
        AudioSink.AudioSinkConfig.Builder(
            Format.Builder().setSampleMimeType(mime).setSampleRate(48_000).setChannelCount(2)
                .setPcmEncoding(if (mime == MimeTypes.AUDIO_RAW) C.ENCODING_PCM_16BIT else Format.NO_VALUE).build(),
        ).build(),
    )

    private fun block(ms: Long): ByteBuffer = ByteBuffer.allocateDirect((ms * BYTES_PER_MS).toInt()).order(ByteOrder.nativeOrder())
    private fun play(atMs: Long, ms: Long) = sink.handleBuffer(block(ms), atMs * 1_000, 1)

    @Test
    fun aShortHoleIsFilledWithSilence() {
        configure()
        play(0, 224)
        play(448, 224)
        play(672, 224)
        assertEquals(listOf(0L to 224L, 224L to 224L, 448L to 224L, 672L to 224L), given)
        assertEquals(listOf(224L), holes)
    }

    @Test
    fun aBlockTheSinkCannotTakeYetIsGivenAgainNotFilledAgain() {
        configure()
        play(0, 100)
        val next = block(100)
        refuse = 2
        assertFalse("the silence has to wait", sink.handleBuffer(next, 300_000, 1))
        assertFalse(sink.handleBuffer(next, 300_000, 1))
        refuse = 0
        assertTrue(sink.handleBuffer(next, 300_000, 1))
        assertEquals(listOf(0L to 100L, 100L to 200L, 300L to 100L), given)
        assertEquals(1, holes.size)
    }

    @Test
    fun longHolesStepsBackAndSlowDriftStayMedia3s() {
        configure()
        play(0, 100)
        play(5_000, 100)
        play(1_000, 100)
        play(1_100, 100)
        assertEquals("a long hole, and a step back", listOf(0L, 5_000L, 1_000L, 1_100L), given.map { it.first })
        given.clear()
        sink.flush()
        repeat(100) { play(it * 102L, 100) } // two ms more by its times than by its sound, each block
        assertEquals("no silence for a drift", 100, given.size)
        assertTrue(holes.isEmpty())
    }

    @Test
    fun soundSentUndecodedAndSoundAfterAStartPassAsTheyAre() {
        configure(MimeTypes.AUDIO_AC3)
        play(0, 100)
        play(400, 100)
        configure()
        play(900, 100)
        sink.flush()
        play(1_300, 100)
        sink.handleDiscontinuity()
        play(1_700, 100)
        assertEquals(listOf(0L, 400L, 900L, 1_300L, 1_700L), given.map { it.first })
    }

    private class Track : TrackOutput {
        val seen = mutableListOf<String>()
        override fun format(format: Format) { seen += format.sampleMimeType.toString() }
        override fun sampleData(input: androidx.media3.common.DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = 0
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = Unit
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { seen += "$timeUs" }
    }

    private fun sound(mime: String?, channels: Int = 6) = Format.Builder().setSampleMimeType(mime).setChannelCount(channels).setSampleRate(48_000).build()

    @Test
    fun oneDamagedFrameChangesNothing() {
        val track = Track()
        val settled = SettledSound(track)
        var time = 0L
        fun frame(format: Format?) { format?.let(settled::format); settled.sampleMetadata(time++, C.BUFFER_FLAG_KEY_FRAME, 10, 0, null) }
        frame(sound(MimeTypes.AUDIO_AC3))
        frame(null)
        frame(sound(MimeTypes.AUDIO_E_AC3)) // 2: damaged
        frame(sound(MimeTypes.AUDIO_AC3))
        frame(sound(null)) // 4: damaged
        frame(sound(null)) // 5
        frame(sound(MimeTypes.AUDIO_AC3))
        frame(sound(MimeTypes.AUDIO_AC3, channels = 2)) // 7: a real change, from its second frame on
        frame(null)
        assertEquals(listOf("audio/ac3", "0", "1", "3", "6", "audio/ac3", "8"), track.seen)
    }

    @Test
    fun aFrameHeaderThatCannotBeStartsAgainAtTheNextPacket() {
        val calls = mutableListOf<String>()
        val guard = DolbyGuard(object : TsPayloadReader {
            override fun init(timestampAdjuster: TimestampAdjuster, output: ExtractorOutput, idGenerator: TsPayloadReader.TrackIdGenerator) = Unit
            override fun seek() { calls += "seek" }
            override fun consume(data: ParsableByteArray, flags: Int) { calls += "consume"; if (flags == 1) throw ArrayIndexOutOfBoundsException("length=19; index=27") }
        })
        guard.consume(ParsableByteArray(1), 1)
        guard.consume(ParsableByteArray(1), 0)
        assertEquals(listOf("consume", "seek", "consume"), calls)
    }

    private companion object {
        const val BYTES_PER_MS = 48L * 4
    }
}

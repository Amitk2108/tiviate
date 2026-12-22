package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Volume boost and night mode (Reddit, iAm_Dhillon): decoded PCM16 only, never clipping. */
class LoudnessTest {
    private val stereo = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

    private fun run(p: Loudness, frames: Int, level: Int): ShortArray {
        assertEquals(stereo, p.configure(stereo))
        p.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        repeat(frames) { input.putShort(level.toShort()).putShort((-level).toShort()) }
        input.flip()
        p.queueInput(input)
        val out = p.output.order(ByteOrder.nativeOrder())
        return ShortArray(out.remaining() / 2) { out.short }
    }

    @Test
    fun offOrNotPcm16StaysOutOfTheChain() {
        assertSame(AudioFormat.NOT_SET, Loudness(0, false).configure(stereo))
        assertSame(AudioFormat.NOT_SET, Loudness(6, false).configure(AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)))
        assertFalse(Loudness(0, false).apply { configure(stereo) }.isActive)
    }

    @Test
    fun sixDecibelsDoublesAQuietSignal() {
        val out = run(Loudness(6, false), 100, 1_000)
        assertTrue("left ${out[0]}", out[0] in 1_980..2_010)
        assertTrue("right ${out[1]}", out[1] in -2_010..-1_980)
    }

    @Test
    fun aBoostedLoudSignalIsLimitedNotClipped() {
        val out = run(Loudness(12, false), 100, 30_000)
        assertTrue(out.all { abs(it.toInt()) in 29_000..32_767 })
        assertEquals("the limiter eases towards full scale", 0.9f, Loudness.limit(0.9f), 0f)
        assertTrue("never past full scale", Loudness.limit(4f) <= 1f && Loudness.limit(-4f) >= -1f && Loudness.limit(0.95f) in 0.9f..1f)
    }

    @Test
    fun nightModeLiftsQuietSoundAndLowersLoudSound() {
        val quiet = run(Loudness(0, true), 4_800, 2_000).last()
        val loud = run(Loudness(0, true), 4_800, 28_000).last()
        assertTrue("quiet speech gets louder ($quiet)", abs(quiet.toInt()) > 2_000)
        assertTrue("loud parts get quieter ($loud)", abs(loud.toInt()) < 28_000)
    }
}

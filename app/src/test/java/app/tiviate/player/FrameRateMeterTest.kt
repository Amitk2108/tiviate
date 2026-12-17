package app.tiviate.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reddit (Mi Box S): MPEG-TS streams don't state their frame rate, so Tiviate measures it from the frames. */
class FrameRateMeterTest {
    /** Feeds [count] frames whose gaps repeat [gapsUs], returning the meter's last answer. */
    private fun FrameRateMeter.feed(count: Int, vararg gapsUs: Long, startUs: Long = 1_000_000): Float? {
        var t = startUs
        var last: Float? = null
        repeat(count) { i ->
            last = onFrame(t)
            t += gapsUs[i % gapsUs.size]
        }
        return last
    }

    @Test
    fun twentyFiveFramesASecondIsFoundOnceEnoughFramesAgree() {
        val meter = FrameRateMeter(window = 30)
        assertNull("not enough frames yet", meter.feed(20, 40_000))
        assertEquals(25f, meter.feed(20, 40_000, startUs = 2_000_000)!!, 0.001f)
    }

    @Test
    fun ntscRatesFromNinetyKilohertzTimestampsSnapToTheirStandardValues() {
        assertEquals(29.97f, FrameRateMeter().feed(40, 33_366, 33_367, 33_367)!!, 0.001f)
        assertEquals(59.94f, FrameRateMeter().feed(40, 16_683, 16_683, 16_684)!!, 0.001f)
        assertEquals(23.976f, FrameRateMeter().feed(40, 41_708, 41_709, 41_708)!!, 0.001f)
        assertEquals(50f, FrameRateMeter().feed(40, 20_000)!!, 0.001f)
    }

    @Test
    fun aDroppedFrameOrAJumpInTheStreamDoesNotChangeTheAnswer() {
        val meter = FrameRateMeter(window = 30)
        meter.feed(40, 40_000)
        assertEquals(25f, meter.onFrame(10_000_000)!!, 0.001f) // the stream jumped ahead
        assertEquals(25f, meter.onFrame(10_080_000)!!, 0.001f) // one frame dropped
        assertEquals(25f, meter.feed(5, 40_000, startUs = 10_120_000)!!, 0.001f)
    }

    @Test
    fun anUnusualRateGivesNoAnswerSoTheScreenIsLeftAlone() {
        assertNull(FrameRateMeter().feed(40, 70_000)) // ~14.3 fps
    }

    @Test
    fun resetForgetsThePreviousChannel() {
        val meter = FrameRateMeter(window = 30)
        meter.feed(40, 40_000)
        meter.reset()
        assertNull(meter.onFrame(50_000_000))
        assertEquals(50f, meter.feed(40, 20_000, startUs = 50_020_000)!!, 0.001f)
    }

    /** A slow box shows only some frames (the emulator dropped 210 of 300): the gaps are 1, 2, 3… frames, never less. */
    @Test
    fun aBoxThatDropsMostFramesStillFindsTheRate() {
        val meter = FrameRateMeter(window = 30)
        var last: Float? = null
        for (i in 0 until 400) if (i % 10 in setOf(0, 1, 4, 7)) last = meter.onFrame(1_000_000L + i * 40_000L) // 60 % dropped
        assertEquals(25f, last!!, 0.001f)
    }
}

/** Discussion #121: tunnelled video gives only a count of frames shown, sampled once a second. */
class FrameCountRateTest {
    private fun rate(fps: Double, seconds: Int = 8, playing: Boolean = true): Float? {
        val meter = FrameCountRate()
        var found: Float? = null
        for (s in 0..seconds) meter.onSample(s * 1_000L, playing, (s * fps).toLong())?.let { found = it }
        return found
    }

    @Test
    fun countsTheRateAfterSixSecondsOfPlaying() {
        assertEquals(25f, rate(25.0)!!, 0.001f)
        assertEquals(50f, rate(50.0)!!, 0.001f)
        assertEquals(59.94f, rate(59.94)!!, 0.001f)
        assertNull(rate(25.0, seconds = 5))
    }

    @Test
    fun nothingWhilePausedOrBuffering() {
        assertNull(rate(25.0, playing = false))
    }
}

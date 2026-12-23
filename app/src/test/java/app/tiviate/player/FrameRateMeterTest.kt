package app.tiviate.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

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

    private val rates = listOf(24.0, 24_000 / 1001.0, 25.0, 30_000 / 1001.0, 30.0, 50.0, 60_000 / 1001.0, 60.0)

    /** Every answer in turn for [count] frames at [fps], each frame's exact time in µs changed by [stamp]; [drop] of them never shown. */
    private fun answers(fps: Double, count: Int = 1_500, drop: Double = 0.0, seed: Long = 1, stamp: (Double) -> Long): List<Float> {
        val meter = FrameRateMeter()
        val random = Random(seed)
        val found = ArrayList<Float>()
        for (i in 0 until count) {
            if (random.nextDouble() < drop) continue
            meter.onFrame(stamp(1_000_000 + i * 1_000_000 / fps))?.let { if (it != found.lastOrNull()) found += it }
        }
        return found
    }

    /** 60 and 59.94 (24 and 23.976) are 0.1 % apart: the same screen modes suit both. */
    private fun assertOneRightAnswer(what: String, fps: Double, found: List<Float>) =
        assertTrue("$what: $fps fps gave $found", found.size == 1 && abs(found[0] - fps) / fps < 0.002)

    /** #95: 60 fps in whole milliseconds is 16, 17, 17 ms apart; 16 ms alone is 62.5 fps, which is no standard rate. */
    @Test
    fun timestampsInWholeMillisecondsGiveTheRate() {
        for (fps in rates) for (drop in listOf(0.0, 0.3)) {
            assertOneRightAnswer("$drop dropped", fps, answers(fps, drop = drop) { Math.round(it / 1_000) * 1_000 })
        }
    }

    @Test
    fun ninetyKilohertzTimestampsGiveTheExactRate() {
        for (fps in rates) {
            val found = answers(fps) { Math.round(it * 0.09) * 100 / 9 }
            assertEquals("$fps fps gave $found", 1, found.size)
            assertEquals(fps.toFloat(), found[0], 0.001f)
        }
    }

    /** 24 fps a millisecond off either way was read as 25, which switches the TV to 50 Hz. */
    @Test
    fun unsteadyTimestampsNeverGiveANeighbouringRate() = unsteady(offUs = 1_000)

    /** Each new answer can switch the TV's mode, so 50 fps must not come and go as 48. */
    @Test
    fun veryUnsteadyTimestampsDoNotMakeTheAnswerJump() = unsteady(offUs = 2_000)

    private fun unsteady(offUs: Int) {
        for (fps in rates) for (drop in listOf(0.0, 0.3)) for (seed in 1L..5L) {
            val random = Random(seed)
            fun off() = (random.nextDouble() * 2 - 1) * offUs
            assertOneRightAnswer("± $offUs µs, $drop dropped, seed $seed", fps, answers(fps, drop = drop, seed = seed) { (it + off()).toLong() })
        }
    }

    @Test
    fun aRealChangeOfRateIsFollowedWithoutPassingThroughOthers() {
        for ((from, to) in listOf(24.0 to 30.0, 30.0 to 24.0, 25.0 to 50.0, 50.0 to 25.0, 50.0 to 60.0, 60.0 to 50.0, 25.0 to 60_000 / 1001.0)) {
            for (stepUs in listOf(1L, 1_000L)) {
                val meter = FrameRateMeter()
                var t = 0.0
                val found = (0 until 300).mapNotNull { i ->
                    t += 1_000_000 / (if (i < 100) from else to)
                    meter.onFrame(Math.round(t / stepUs) * stepUs)
                }.distinct()
                assertEquals("$from to $to in steps of $stepUs µs: $found", 2, found.size)
                assertEquals(from, found[0].toDouble(), from * 0.002)
                assertEquals(to, found[1].toDouble(), to * 0.002)
            }
        }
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

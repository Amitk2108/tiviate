package app.tiviate.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleClockTest {

    @Test
    fun aSkewedSubtitlePidIsSnappedToTheStreamClockForEachSample() {
        val clock = SubtitleStreamClock()
        clock.observe(10_000_000)
        // ~4776 s behind: not a normal early subtitle, so the PID is on another epoch.
        assertEquals(10_000_000L, clock.fix(-4_766_000_000L))
        // Each page gets the stream's current time, not the raw subtitle spacing (which drifts).
        clock.observe(10_033_333)
        assertEquals(10_033_333L, clock.fix(-4_765_000_000L))
        clock.observe(12_000_000)
        assertEquals(12_000_000L, clock.fix(-4_763_100_000L))
    }

    @Test
    fun aHealthySubtitlePidIsLeftAlone() {
        val clock = SubtitleStreamClock()
        clock.observe(10_000_000)
        assertEquals(10_150_000L, clock.fix(10_150_000))
        clock.observe(10_500_000)
        assertEquals(10_620_000L, clock.fix(10_620_000))
    }

    @Test
    fun aSubtitleArrivingBeforeAnyOrdinarySampleKeepsItsRawTime() {
        val clock = SubtitleStreamClock()
        assertEquals(-4_766_000_000L, clock.fix(-4_766_000_000L))
        clock.observe(10_000_000)
        assertEquals(10_000_000L, clock.fix(-4_765_900_000L))
    }

    @Test
    fun theOrdinaryClockIsTheNewestOrdinarySample() {
        val clock = SubtitleStreamClock()
        clock.observe(10_000_000)
        clock.observe(10_200_000)
        clock.observe(10_100_000) // an out-of-order PES does not move the clock back
        clock.observe(C.TIME_UNSET)
        assertEquals(10_200_000L, clock.fix(-4_766_000_000L))
    }

    @Test
    fun aSubtitlePidFarAheadIsAlsoReanchored() {
        val clock = SubtitleStreamClock()
        clock.observe(10_000_000)
        assertEquals(10_000_000L, clock.fix(30_000_000L))
    }

    @Test
    fun onceSkewedAllSamplesStayOnTheStreamClock() {
        val clock = SubtitleStreamClock()
        clock.observe(10_000_000)
        assertEquals(10_000_000L, clock.fix(-4_766_000_000L))
        clock.observe(10_500_000)
        // Even a sample that happens to land near the ordinary clock is from the same broken PID.
        assertEquals(10_500_000L, clock.fix(10_400_000L))
    }

    @Test
    fun aSeekOrDiscontinuityResetsTheClock() {
        val clock = SubtitleStreamClock()
        clock.observe(100_000_000)
        assertEquals(100_000_000L, clock.fix(-4_676_000_000L))
        clock.reset()
        // After seeking back, the old high-watermark must not snap new pages into the future.
        clock.observe(10_000_000)
        assertEquals(10_000_000L, clock.fix(-4_766_000_000L))
        clock.observe(10_500_000)
        // And a healthy PID stays healthy on the new timeline.
        clock.reset()
        clock.observe(10_000_000)
        assertEquals(10_100_000L, clock.fix(10_100_000))
    }
}

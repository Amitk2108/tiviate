package app.tiviate.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import app.tiviate.data.DisplayMode
import org.junit.Test

class NumberEntryTest {

    @Test
    fun digitsAccumulateAndCommitAfterDelay() {
        val e = NumberEntry(commitDelayMs = 1_500)
        e.append(1, nowMs = 0)
        e.append(2, nowMs = 400)
        assertEquals("12", e.text)
        assertNull(e.commitIfDue(nowMs = 1_800))
        assertEquals(12, e.commitIfDue(nowMs = 1_900))
        assertEquals("", e.text)
    }

    @Test
    fun capsAtFourDigitsAndIgnoresLeadingZeroOnly() {
        val e = NumberEntry()
        listOf(1, 2, 3, 4, 5).forEach { e.append(it, 0) }
        assertEquals("1234", e.text)
        val z = NumberEntry()
        z.append(0, 0)
        assertNull(z.commitIfDue(10_000))
    }
}

class DisplayModeMatcherTest {

    private val modes = listOf(
        DisplayModeInfo(1, 1920, 1080, 60f),
        DisplayModeInfo(2, 1920, 1080, 50f),
        DisplayModeInfo(3, 1920, 1080, 23.976f),
        DisplayModeInfo(4, 3840, 2160, 60f),
        DisplayModeInfo(5, 3840, 2160, 50f),
    )

    @Test
    fun picksExactOrIntegerMultipleAtCurrentResolution() {
        val current = modes[0]
        assertEquals(2, DisplayModeMatcher.pick(modes, current, 25f)?.id)
        assertEquals(2, DisplayModeMatcher.pick(modes, current, 50f)?.id)
        assertEquals(3, DisplayModeMatcher.pick(modes, current, 23.976f)?.id)
        assertEquals(1, DisplayModeMatcher.pick(modes, current, 30f)?.id)
        assertEquals(5, DisplayModeMatcher.pick(modes, modes[3], 25f)?.id)
    }

    @Test
    fun aTvThatAlsoOffers25And30HzStillGets50And60() {
        val tv = listOf(25f, 30f, 50f, 60f, 24f, 120f).mapIndexed { i, hz -> DisplayModeInfo(i, 1920, 1080, hz) }
        assertEquals(50f, DisplayModeMatcher.pick(tv, tv[3], 25f)?.refreshRate)
        assertEquals(60f, DisplayModeMatcher.pick(tv, tv[3], 30f)?.refreshRate)
        assertEquals(24f, DisplayModeMatcher.pick(tv, tv[3], 24f)?.refreshRate)
        assertEquals(120f, DisplayModeMatcher.pick(tv, tv[3], 40f)?.refreshRate) // nothing up to 60 Hz fits
    }

    @Test
    fun noSwitchWhenNothingMatches() {
        assertNull(DisplayModeMatcher.pick(listOf(DisplayModeInfo(1, 1920, 1080, 60f)), DisplayModeInfo(1, 1920, 1080, 60f), 25f))
        assertNull(DisplayModeMatcher.pick(modes, modes[0], 0f))
    }

    @Test
    fun videoFrameFollowsDisplayModeAndZoom() {
        fun f(mode: DisplayMode, vw: Int, vh: Int, zoom: Int = 100) = videoFrame(mode, zoom, 1920, 1080, vw, vh).let { it.width to it.height }
        assertEquals(1920 to 1080, f(DisplayMode.FIT, 1280, 720))
        assertEquals("4:3 video fits with side bars", 1440 to 1080, f(DisplayMode.FIT, 640, 480))
        assertEquals("stretch ignores the video shape", 1920 to 1080, f(DisplayMode.FILL, 640, 480))
        assertEquals("fill screen crops top and bottom", 1920 to 1440, f(DisplayMode.ZOOM, 640, 480))
        assertEquals(1920 to 1080, f(DisplayMode.RATIO_16_9, 640, 480))
        assertEquals(1440 to 1080, f(DisplayMode.RATIO_4_3, 1280, 720))
        assertEquals("zoom enlarges the frame", 2304 to 1296, f(DisplayMode.FIT, 1280, 720, zoom = 120))
        assertEquals("unknown video size fills the screen", 1920 to 1080, f(DisplayMode.FIT, 0, 0))
    }
}

/** GitHub #81: holding Left/Right in the archive goes faster the longer it is held. */
class ArchiveSkipTest {
    @Test
    fun aHeldSkipGrowsFromTheSetStepToOneAndThenFiveMinutes() {
        assertEquals("a press: the set skip", 10, archiveStepSec(heldMs = 0, skipSec = 10))
        assertEquals(10, archiveStepSec(heldMs = 1_400, skipSec = 10))
        assertEquals("held a while: a minute", 60, archiveStepSec(heldMs = 2_000, skipSec = 10))
        assertEquals("held long: five minutes", 300, archiveStepSec(heldMs = 5_000, skipSec = 10))
        assertEquals("a bigger set skip is never made smaller", 600, archiveStepSec(heldMs = 5_000, skipSec = 600))
    }
}

/** Discussion #225 (universam1): Left/Right on a film's picture grow while held or pressed quickly in a row. */
class SeekStreakTest {
    @Test
    fun aSinglePressKeepsTheTenSecondStep() {
        val s = SeekStreak()
        assertEquals(10_000L, s.step(back = false, repeat = false, atMs = 50_000))
        assertEquals("pressed again later: a new start", -10_000L, s.step(back = true, repeat = false, atMs = 60_000))
        assertEquals(-10_000L, s.step(back = true, repeat = false, atMs = 70_000))
    }

    @Test
    fun aHeldKeyGrowsInTheSeekBarsSteps() {
        val s = SeekStreak()
        s.step(back = false, repeat = false, atMs = 0)
        assertEquals("a repeat right after a step waits", null, s.step(back = false, repeat = true, atMs = 100))
        val held = (1L..17L).associate { it * 1_000 to s.step(back = false, repeat = true, atMs = it * 1_000) }
        assertEquals(listOf(10_000L, 30_000L, 60_000L, 180_000L, 600_000L), listOf(1_000L, 2_000L, 5_000L, 10_000L, 17_000L).map { held[it] })
        assertEquals("a hold that began elsewhere, much later: small again", 10_000L, s.step(back = false, repeat = true, atMs = 90_000))
    }

    @Test
    fun quickPressesGrowAndTheOtherWayStartsAgain() {
        val s = SeekStreak()
        val steps = (0..5).map { s.step(back = false, repeat = false, atMs = it * 400L) }
        assertEquals(listOf(10_000L, 10_000L, 10_000L, 10_000L, 30_000L, 30_000L), steps)
        assertEquals(-10_000L, s.step(back = true, repeat = false, atMs = 2_200))
    }
}

/** Reddit (alex-young5808): switching channels on a wide phone, the kept picture isn't stretched to the screen and back. */
class KeptVideoSizeTest {
    @Test
    fun whileTheNextChannelsSizeIsUnknownTheLastOneStandsIn() {
        val last = androidx.compose.ui.unit.IntSize(1920, 1080)
        assertEquals(last, keptVideoSize(androidx.compose.ui.unit.IntSize(0, 0), last))
        assertEquals(androidx.compose.ui.unit.IntSize(720, 576), keptVideoSize(androidx.compose.ui.unit.IntSize(720, 576), last))
        // On a 20:9 phone the frame then stays 16:9 (Fit), not the whole screen.
        val phone = videoFrame(DisplayMode.FIT, 100, 2400, 1080, last.width, last.height)
        assertEquals(1920, phone.width)
    }
}

class SubtitleSyncTest {
    @Test
    fun heldStepAcceleratesFrom100MsTo500Ms() {
        assertEquals(100, subtitleSyncStepMs(heldMs = 0))
        assertEquals(100, subtitleSyncStepMs(heldMs = 1_199))
        assertEquals(500, subtitleSyncStepMs(heldMs = 1_200))
        assertEquals(500, subtitleSyncStepMs(heldMs = 10_000))
    }

    @Test
    fun deltaLabelFormatsMillisecondsSecondsAndMinutesWithoutLimit() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.US)
            assertEquals("0 ms", subtitleSyncDeltaLabel(0))
            assertEquals("+100 ms", subtitleSyncDeltaLabel(100))
            assertEquals("−900 ms", subtitleSyncDeltaLabel(-900))
            assertEquals("+1.0 s", subtitleSyncDeltaLabel(1_000))
            assertEquals("−1.5 s", subtitleSyncDeltaLabel(-1_500))
            assertEquals("+45.0 s", subtitleSyncDeltaLabel(45_000))
            assertEquals("+1m 05.0s", subtitleSyncDeltaLabel(65_000))
            assertEquals("−2m 03.5s", subtitleSyncDeltaLabel(-123_500))
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }

    @Test
    fun labelFormatsZeroMillisecondsAndSeconds() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.US)
            assertEquals("0 ms", subtitleSyncLabel(0))
            assertEquals("Subtitles 100 ms later", subtitleSyncLabel(100))
            assertEquals("Subtitles 900 ms later", subtitleSyncLabel(900))
            assertEquals("Subtitles 100 ms earlier", subtitleSyncLabel(-100))
            assertEquals("Subtitles 900 ms earlier", subtitleSyncLabel(-900))
            assertEquals("Subtitles 1 s later", subtitleSyncLabel(1_000))
            assertEquals("Subtitles 1 s earlier", subtitleSyncLabel(-1_000))
            assertEquals("Subtitles 1.5 s later", subtitleSyncLabel(1_500))
            assertEquals("Subtitles 1.5 s earlier", subtitleSyncLabel(-1_500))
            assertEquals("Subtitles 65 s later", subtitleSyncLabel(65_000))
            assertEquals("Subtitles 65.5 s earlier", subtitleSyncLabel(-65_500))
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }
}

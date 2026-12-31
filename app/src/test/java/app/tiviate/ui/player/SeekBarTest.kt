package app.tiviate.ui.player

import app.tiviate.player.SeekInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class SeekBarTest {

    @Test
    fun filmsShowPlayedAndTotal() {
        assertEquals("1:05" to "1:42:03", seekLabels(SeekInfo(positionMs = 65_400, durationMs = 6_123_000, live = false)))
        assertEquals("0:00" to "0:12", seekLabels(SeekInfo(0, 12_000, false)))
    }

    @Test
    fun aDragShowsWhereItWillLand() {
        assertEquals("1:00:00" to "2:00:00", seekLabels(SeekInfo(5_000, 7_200_000, false), draggedMs = 3_600_000))
    }

    @Test
    fun liveShowsHowFarBehind() {
        assertEquals("−5:00" to "Live", seekLabels(SeekInfo(positionMs = 1_500_000, durationMs = 1_800_000, live = true)))
        assertEquals("at the live edge nothing is shown", "" to "Live", seekLabels(SeekInfo(1_795_000, 1_800_000, true)))
    }

    @Test
    fun goLiveShowsWhenBehindLiveOrInTheArchive() {
        assertEquals("rewound live TV", true, behindLive(SeekInfo(1_500_000, 1_800_000, true, rewound = true), archive = false))
        // HLS live plays some 20 s behind the list's end by itself: that is the live picture, not "behind live".
        assertEquals("live, as it plays by itself", false, behindLive(SeekInfo(1_780_000, 1_800_000, true), archive = false))
        assertEquals("a film", false, behindLive(SeekInfo(5_000, 7_200_000, false), archive = false))
        assertEquals("an archived programme", true, behindLive(SeekInfo(5_000, 3_600_000, false), archive = true))
        assertEquals("nothing to seek", false, behindLive(null, archive = false))
    }

    @Test
    fun liveRewoundShowsTheTimeOfDay() {
        val now = java.util.Calendar.getInstance().apply { set(2026, 11, 30, 22, 15, 30) }.timeInMillis
        assertEquals("−5:00 · 22:10:30" to "Live", seekLabels(SeekInfo(1_500_000, 1_800_000, true), nowMs = now))
        assertEquals("" to "Live", seekLabels(SeekInfo(1_795_000, 1_800_000, true), nowMs = now))
    }
}

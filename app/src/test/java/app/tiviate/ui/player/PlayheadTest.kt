package app.tiviate.ui.player

import app.tiviate.player.SeekInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayheadTest {
    private val hour = 3_600_000L
    private val now = 100 * hour

    @Test
    fun rewoundLiveTvPlaysAnEarlierTime() {
        assertEquals(now - 5 * hour, playedAtMs(SeekInfo(hour, 6 * hour, live = true, rewound = true), now))
    }

    @Test
    fun theLiveEdgeAndFilmsHaveNoEarlierTime() {
        assertNull(playedAtMs(SeekInfo(6 * hour - 30_000, 6 * hour, live = true), now))
        assertNull(playedAtMs(SeekInfo(6 * hour - 5_000, 6 * hour, live = true, rewound = true), now))
        assertNull(playedAtMs(SeekInfo(hour, 6 * hour, live = false), now))
        assertNull(playedAtMs(null, now))
    }

    @Test
    fun aProgrammeStartIsFoundInTheWindowWhileItReachesBackThatFar() {
        val rewound = SeekInfo(2 * hour, 6 * hour, live = true, rewound = true)
        val watched = now - 4 * hour
        assertEquals(hour, startInWindow(rewound, watched - hour, now))
        assertNull(startInWindow(rewound, watched - 3 * hour, now))
        assertNull(startInWindow(rewound, watched + 1, now))
        assertEquals(5 * hour, startInWindow(SeekInfo(6 * hour, 6 * hour, live = true), now - hour, now))
        // Live, 30 s behind the window's end: an hour before now is 59.5 minutes before the picture.
        assertEquals(5 * hour, startInWindow(SeekInfo(6 * hour - 30_000, 6 * hour, live = true), now - hour, now))
    }
}

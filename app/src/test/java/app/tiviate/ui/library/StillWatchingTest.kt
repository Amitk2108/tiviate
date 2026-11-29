package app.tiviate.ui.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StillWatchingTest {
    @Test
    fun asksAtTheEndOfTheThirdEpisodeNobodyTouched() {
        assertFalse("the one the viewer started", stillWatchingDue(autoPlays = 0, hadInput = false))
        assertFalse(stillWatchingDue(autoPlays = 1, hadInput = false))
        assertTrue(stillWatchingDue(autoPlays = 2, hadInput = false))
    }

    @Test
    fun aKeyOrATouchDuringTheEpisodeMeansSomeoneIsThere() = assertFalse(stillWatchingDue(autoPlays = 5, hadInput = true))

    @Test
    fun theLimitCounts() = assertTrue(stillWatchingDue(autoPlays = 0, hadInput = false, limit = 1))
}

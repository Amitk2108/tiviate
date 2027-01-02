package app.tiviate.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Discussion #224: a box that restarts while channels change. */
class RestartGuardTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "channel-change") }
    private var boots = 7

    private fun guard() = RestartGuard(file) { boots }
    private fun waitFor(there: Boolean) { for (i in 1..200) { if (file.exists() == there) return; Thread.sleep(10) }; assertEquals(there, file.exists()) }

    @Test
    fun aRestartWhileAChannelStartedIsTold() {
        guard().changing("a 50 fps → b")
        waitFor(there = true)
        Thread.sleep(50)
        boots++
        assertEquals("a 50 fps → b", guard().restartedDuring())
        assertNull("told once", guard().restartedDuring())
    }

    @Test
    fun theAppClosedByItselfIsNoRestart() {
        guard().changing("a → b")
        waitFor(there = true)
        Thread.sleep(50)
        assertNull(guard().restartedDuring())
        assertFalse(file.exists())
    }

    @Test
    fun aChannelThatPlaysLeavesNothing() {
        val g = guard()
        g.changing("a → b")
        g.steady()
        waitFor(there = false)
        boots++
        assertNull(guard().restartedDuring())
    }
}

class StartLimitsTest {
    @Test fun oneBadMomentInALongWatchIsNotSent() {
        assertTrue(oneBadMoment(shown = 1_232_945, late = 4_788)) // report 737
        assertFalse(oneBadMoment(shown = 828, late = 465)) // report 758
        assertFalse(oneBadMoment(shown = 0, late = 0))
    }

    /** GitHub #230: "after 5 s" began a slow DASH or HLS channel again before its first piece was there. */
    @Test
    fun channelsInPiecesGetMoreTime() {
        assertEquals(5_000L, stuckLimitMs(5, inPieces = false))
        assertEquals(15_000L, stuckLimitMs(5, inPieces = true))
        assertEquals(30_000L, stuckLimitMs(30, inPieces = true))
    }

    /** Reports 753 and 779: one picture shown, the next one due in 12 s. */
    @Test
    fun aPictureThatIsNotDueYetIsWaitedFor() {
        assertTrue(nextPictureNotDue(shown = 1, gapMs = 12_000, playedMs = 7_000))
        assertFalse("its time has passed", nextPictureNotDue(shown = 1, gapMs = 12_000, playedMs = 18_500))
        assertFalse("pictures were shown: it stopped", nextPictureNotDue(shown = 40, gapMs = 12_000, playedMs = 7_000))
        assertFalse("an ordinary stream", nextPictureNotDue(shown = 1, gapMs = 40, playedMs = 7_000))
        assertFalse("wrong times", nextPictureNotDue(shown = 1, gapMs = 3_000_000, playedMs = 7_000))
    }

    @Test
    fun theGapIsTheOneBetweenTheFirstTwoShown() {
        SentPictures.reset()
        assertEquals(0L, SentPictures.firstGapMs)
        listOf(1_000L, 13_120, 13_040, 13_080).forEach { SentPictures.onPicture(it * 1_000) }
        assertEquals(12_040L, SentPictures.firstGapMs)
        SentPictures.newStream()
        listOf(0L, 120, 40, 80).forEach { SentPictures.onPicture(it * 1_000) }
        assertEquals(40L, SentPictures.firstGapMs)
    }
}

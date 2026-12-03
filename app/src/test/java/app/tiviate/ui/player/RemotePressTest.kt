package app.tiviate.ui.player

import android.view.KeyEvent
import app.tiviate.data.AppSettings
import app.tiviate.ui.player.RemotePress.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fully customisable remote (owner, 3 Dec 2026): press, double press and hold, each with its own action. */
class RemotePressTest {

    @Test
    fun aShortPressOnAButtonWithAHoldActionIsAPressOnRelease() {
        val p = RemotePress()
        assertNull(p.onKey(down = true, repeatCount = 0, timeMs = 0, hasDouble = false, hasLong = true))
        assertEquals(Kind.SINGLE, p.onKey(down = false, repeatCount = 0, timeMs = 120, hasDouble = false, hasLong = true))
    }

    @Test
    fun holdingPastHalfASecondIsOneHoldAndTheReleaseDoesNothingMore() {
        val p = RemotePress()
        assertNull(p.onKey(true, 0, 0, hasDouble = false, hasLong = true))
        assertNull(p.onKey(true, 1, 250, hasDouble = false, hasLong = true))
        assertEquals(Kind.LONG, p.onKey(true, 5, 520, hasDouble = false, hasLong = true))
        assertNull(p.onKey(true, 6, 570, hasDouble = false, hasLong = true))
        assertNull(p.onKey(false, 0, 700, hasDouble = false, hasLong = true))
    }

    @Test
    fun twoPressesCloseTogetherAreADoublePress() {
        val p = RemotePress()
        assertNull(p.onKey(true, 0, 0, hasDouble = true, hasLong = false))
        assertNull("waits for a second press", p.onKey(false, 0, 100, hasDouble = true, hasLong = false))
        assertNull(p.expire(250))
        assertNull(p.onKey(true, 0, 250, hasDouble = true, hasLong = false))
        assertEquals(Kind.DOUBLE, p.onKey(false, 0, 330, hasDouble = true, hasLong = false))
        assertNull("nothing left waiting", p.expire(1_000))
    }

    @Test
    fun onePressWithNoSecondIsAPressOnceTheWaitIsOver() {
        val p = RemotePress()
        p.onKey(true, 0, 0, hasDouble = true, hasLong = false)
        assertNull(p.onKey(false, 0, 100, hasDouble = true, hasLong = false))
        assertTrue(p.waiting)
        assertNull("too early", p.expire(300))
        assertEquals(Kind.SINGLE, p.expire(400))
        assertFalse(p.waiting)
        assertNull(p.expire(800))
    }

    @Test
    fun withoutADoubleActionAPressCountsAtOnce() {
        val p = RemotePress()
        p.onKey(true, 0, 0, hasDouble = false, hasLong = true)
        assertEquals(Kind.SINGLE, p.onKey(false, 0, 90, hasDouble = false, hasLong = true))
        assertFalse(p.waiting)
    }

    /** Next / previous playlist: round the enabled playlists, from the one playing. */
    @Test
    fun playlistStepsGoRoundTheList() {
        assertEquals(1L, RemoteButtons.stepPlaylist(listOf(1L, 2L, 3L), current = 3L, forward = true))
        assertEquals(3L, RemoteButtons.stepPlaylist(listOf(1L, 2L, 3L), current = 1L, forward = false))
        assertEquals(2L, RemoteButtons.stepPlaylist(listOf(1L, 2L, 3L), current = 1L, forward = true))
        assertEquals("not in the list: the first", 1L, RemoteButtons.stepPlaylist(listOf(1L, 2L), current = 9L, forward = true))
        assertNull("one playlist: nowhere to go", RemoteButtons.stepPlaylist(listOf(1L), current = 1L, forward = true))
    }

    /** Holding Back (the failsafe) gives OK, the arrows and CH± their own keys back; the extra buttons keep their choices. */
    @Test
    fun theFailsafeBringsBackTheNormalKeys() {
        val s = AppSettings(
            remoteAdvanced = true,
            buttonActions = mapOf(KeyEvent.KEYCODE_PROG_RED to "option_guide", KeyEvent.KEYCODE_DPAD_CENTER to RemoteButtons.NOTHING),
            buttonDoubleActions = mapOf(KeyEvent.KEYCODE_DPAD_RIGHT to RemoteButtons.NEXT_PLAYLIST, KeyEvent.KEYCODE_PROG_BLUE to RemoteButtons.EXIT),
            buttonLongActions = mapOf(KeyEvent.KEYCODE_DPAD_LEFT to RemoteButtons.PREVIOUS_PLAYLIST),
        )
        val back = RemoteButtons.restoreNormalKeys(s)
        assertFalse(back.remoteAdvanced)
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_RED to "option_guide"), back.buttonActions)
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_BLUE to RemoteButtons.EXIT), back.buttonDoubleActions)
        assertEquals(emptyMap<Int, String>(), back.buttonLongActions)
    }

    /** Back and the digits are never offered, not even in advanced mode: Back is the way out, the digits pick channels. */
    @Test
    fun backAndTheDigitsAreNeverOffered() {
        val never = listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_9)
        assertTrue((RemoteButtons.KEYS + RemoteButtons.ADVANCED_KEYS).none { it.first in never })
        assertTrue(RemoteButtons.ADVANCED_KEYS.any { it.first == KeyEvent.KEYCODE_DPAD_CENTER })
    }
}

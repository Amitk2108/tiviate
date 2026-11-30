package app.tiviate.ui.player

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteButtonsTest {
    @Test
    fun choicesSurviveSavingAndLoading() {
        val map = mapOf(KeyEvent.KEYCODE_PROG_RED to "option_guide", KeyEvent.KEYCODE_MENU to RemoteButtons.NOTHING)
        assertEquals(map, RemoteButtons.decode(RemoteButtons.encode(map)))
    }

    /** A stored action a later version no longer knows is dropped: the button then works as it always did. */
    @Test
    fun unknownActionsAndBrokenEntriesAreIgnored() {
        assertEquals(emptyMap<Int, String>(), RemoteButtons.decode(setOf("183=option_gone", "x=option_guide", "184")))
    }

    /** OK, the arrows, Back, CH± and the digits are never offered, so moving around can't be lost. */
    @Test
    fun navigationKeysAreNeverRemappable() {
        val fixed = listOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_9,
        )
        assertTrue(RemoteButtons.KEYS.none { it.first in fixed })
    }
}

package app.tiviate.ui.organise

import app.tiviate.data.DEFAULT_OPTION_CARDS
import org.junit.Assert.assertEquals
import org.junit.Test

/** GitHub #84 (Denio-7): Reload (0.9.0) was missing from Settings → Remote control → Option cards. */
class OptionCardsTest {
    @Test
    fun everyOptionCardCanBeOrderedAndHidden() {
        assertEquals(emptySet<String>(), OPTION_CARD_TITLES.keys - DEFAULT_OPTION_CARDS.toSet())
    }

    /** Reddit (dberthia): "Previous" read as the channel above in the list; it is the one watched last. */
    @Test
    fun theChannelWatchedBeforeIsCalledLastChannel() {
        assertEquals("Last channel", OPTION_CARD_TITLES["option_previous"])
    }
}

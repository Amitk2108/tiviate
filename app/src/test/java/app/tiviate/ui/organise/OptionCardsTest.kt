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

    /** GitHub #206 (zlxyc): Sources was a card of the options but not in the list, so it could be neither hidden nor moved. */
    @Test
    fun everyCardThePlayerShowsIsInTheList() {
        val player = java.io.File("src/main/java/app/tiviate/ui/player/PlayerScreen.kt").readText()
        val shown = Regex("""OptionItem\("(option_\w+)"""").findAll(player).map { it.groupValues[1] }.toSet()
        // Back to live and Exit fullscreen take the place of Pause and TV guide (optionOrder), not their own.
        assertEquals(emptySet<String>(), shown - DEFAULT_OPTION_CARDS.toSet() - setOf("option_live", "option_exit_fullscreen"))
    }

    /** Reddit (dberthia): "Previous" read as the channel above in the list; it is the one watched last. */
    @Test
    fun theChannelWatchedBeforeIsCalledLastChannel() {
        assertEquals("Last channel", OPTION_CARD_TITLES["option_previous"])
    }

    /** "This game" came after viewers saved their own order: there it goes before Sources, not last. */
    @Test
    fun aNewerCardGoesBeforeItsNeighbourInASavedOrder() {
        val saved = listOf("option_channels", "option_sources", "option_settings")
        val thisGame = app.tiviate.ui.player.optionOrder(saved, "option_this_game")
        org.junit.Assert.assertTrue(thisGame > app.tiviate.ui.player.optionOrder(saved, "option_channels"))
        org.junit.Assert.assertTrue(thisGame < app.tiviate.ui.player.optionOrder(saved, "option_sources"))
    }
}

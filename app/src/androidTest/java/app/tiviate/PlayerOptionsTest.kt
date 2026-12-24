package app.tiviate

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.DisplayMode
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The fullscreen options panel's pickers: audio/subtitles for all channels, display, zoom, stats, sleep. */
@RunWith(AndroidJUnit4::class)
class PlayerOptionsTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private fun settings() = runBlocking { graph.settings.settings.first() }

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            // These tests walk the cards from the row's start (Left stops there): without "Loop lists" (0.8.5, on by default).
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, wrapLists = false) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    private fun focusedText(): String = rule.onAllNodes(isFocused(), useUnmergedTree = false).fetchSemanticsNodes()
        .joinToString { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty() }

    /** Opens the options with Down, then moves Right along the cards (as a viewer would) and presses OK. */
    private fun pressOption(tag: String) {
        if (!rule.onAllNodesWithTagExists("options_panel")) {
            Remote.down()
            rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
            rule.waitForIdle()
        }
        // Cards left of the starting card (e.g. Pause) are reached by going to the start first.
        // Room for every card: more were added since (From the start, Speed…), and Sleep timer sits far along.
        repeat(32) { i ->
            if (runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isSuccess) {
                Remote.ok()
                return
            }
            if (i == 0) Remote.left(4) else Remote.right()
            rule.waitForIdle()
        }
        throw AssertionError("could not reach $tag")
    }

    private fun openOption(tag: String, dialog: String) {
        pressOption(tag)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists(dialog) }
        rule.waitForIdle()
    }

    @Test
    fun audioLanguageForAllChannelsIsSavedAndFollowsTheChoice() {
        rule.waitUntil(10_000) { graph.player.engine.audioTracksOnMain().size == 2 }
        openOption("option_audio", "track_dialog")
        // Remote only: English (playing, focused) → Deutsch → the "all channels" switch.
        Remote.down(2)
        rule.onNodeWithTag("picker_toggle").assertIsFocused()
        Remote.ok()
        rule.waitUntil(3_000) { settings().preferredAudioLanguage == "en" } // the language playing now
        // Up re-enters the list on the row used last (English); move on to Deutsch.
        Remote.up()
        repeat(3) { if (!focusedText().contains("Deutsch")) Remote.down() }
        Remote.ok()
        rule.waitUntil(5_000) { settings().preferredAudioLanguage == "de" }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") } // back to the options
        rule.onNodeWithTag("option_audio").assertIsFocused()
    }

    /** Reddit (AXO831): the channels watched before the previous one get cards of their own, right after it. */
    @Test
    fun earlierChannelsHaveCardsThatPlayThem() {
        val pid = graph.player.current.value!!.playlistId
        val all = runBlocking { graph.channels.list(pid, app.tiviate.data.Category.All) }
        // Watched earlier, oldest first: Delta Kids, Cobalt Movies, Beacon Sports (Aurora News is playing).
        runBlocking { listOf(all[3], all[2], all[1]).forEachIndexed { i, c -> graph.db.history().record(pid, c.stableKey, nowMs = 1_000L + i, watchedSec = 60) } }
        openOption("option_recent_1", "player_screen")
        rule.waitUntil(10_000) { graph.player.current.value?.name == "Beacon Sports" }
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitUntil(3_000) { rule.textExists("Aurora News") } // the channel just left is now among them
    }

    @Test
    fun displayModeAndZoomApplyToAllChannels() {
        openOption("option_display", "display_dialog")
        rule.onNodeWithTag("choice_16:9").activate()
        rule.waitUntil(3_000) { settings().displayMode == DisplayMode.RATIO_16_9 }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") && rule.textExists("16:9") }
        pressOption("option_zoom")
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("zoom_dialog") }
        rule.onNodeWithTag("choice_120%").activate()
        rule.waitUntil(3_000) { settings().zoomPercent == 120 }
    }

    /** GitHub #48 on TV: OK opens the options with Channels, TV guide and Exit in view, in that order, before Pause. */
    @Test
    fun okOpensTheOptionsWithChannelsGuideAndExitInView() {
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        val lefts = listOf("option_channels", "option_guide", "option_exit", "option_playpause")
            .map { rule.onNodeWithTag(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left }
        assertEquals(lefts.sorted(), lefts)
        assertTrue("the row starts at the screen's edge", lefts[0] < 200f)
    }

    /** Reddit report: after a picker closed, the cards row jumped (the card used moved to third place). */
    @Test
    fun theCardsRowStaysPutAfterAPickerCloses() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(16) { if (runCatching { rule.onNodeWithTag("option_sleep").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        rule.onNodeWithTag("option_sleep").assertIsFocused()
        val before = rule.onNodeWithTag("option_sleep").fetchSemanticsNode().boundsInRoot.left
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sleep_dialog") }
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        rule.onNodeWithTag("option_sleep").assertIsFocused()
        assertEquals(before, rule.onNodeWithTag("option_sleep").fetchSemanticsNode().boundsInRoot.left, 2f)
    }

    @Test
    fun statsOverlayToggles() {
        pressOption("option_stats")
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("stats_overlay") && rule.textExists("320 × 180") }
        pressOption("option_stats")
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("stats_overlay") }
    }

    @Test
    fun sleepTimerStartsAndTurnsOff() {
        openOption("option_sleep", "sleep_dialog")
        rule.onNodeWithTag("choice_30 min").activate()
        rule.waitUntil(3_000) { graph.player.sleepMinutes.value == 30 }
        rule.waitUntil(3_000) { rule.textExists("30 min left") }
        pressOption("option_sleep")
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sleep_dialog") }
        rule.onNodeWithTag("choice_Off").activate()
        rule.waitUntil(3_000) { graph.player.sleepMinutes.value == null }
    }

    @Test
    fun displayModeCanBeSetForThisChannelOnly() {
        openOption("option_display", "display_dialog")
        // Remote only: from the ticked "Fit" down to the "Apply to all channels" switch, turn it off, then pick 4:3.
        repeat(6) { if (runCatching { rule.onNodeWithTag("picker_toggle").assertIsFocused() }.isFailure) Remote.down() }
        Remote.ok()
        Remote.up()
        repeat(6) { if (!focusedText().contains("4:3")) Remote.up() }
        Remote.ok()
        val key = graph.player.current.value!!.let { "${it.playlistId}:${it.stableKey}" }
        rule.waitUntil(3_000) { settings().channelDisplayModes[key] == DisplayMode.RATIO_4_3 }
        org.junit.Assert.assertEquals("other channels keep Fit", DisplayMode.FIT, settings().displayMode)
    }

    private fun position(): Long {
        var at = -1L
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync { at = graph.player.engine.seekInfo()?.positionMs ?: -1L }
        return at
    }

    @Test
    fun seekBarMovesTenSecondsWithLeftAndRight() {
        // The test channels are short films, so the options show a seek bar above the cards.
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("seek_line") }
        rule.waitForIdle()
        Remote.up()
        rule.waitUntil(2_000) { runCatching { rule.onNodeWithTag("seek_line").assertIsFocused() }.isSuccess }
        Remote.left(2) // back to the start
        rule.waitUntil(3_000) { position() in 0..2_000 }
        Remote.right()
        rule.waitUntil(2_000) { position() >= 9_000 }
    }

    @Test
    fun pauseThenBackToLive() {
        pressOption("option_playpause")
        rule.waitUntil(3_000) { graph.player.engine.state.value.isPaused }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("option_live") }
        val starts = graph.player.engine.startCount
        pressOption("option_live")
        rule.waitUntil(8_000) { !graph.player.engine.state.value.isPaused && graph.player.engine.startCount > starts && graph.player.engine.state.value.isPlaying }
    }

}

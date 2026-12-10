package app.tiviate

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.Category
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tiviate 0.8.5 on a TV remote: empty groups, loop lists, OK's info bar and Screen off. */
@RunWith(AndroidJUnit4::class)
class Release085Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var playlistId = 0L

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun start(configure: (AppSettings) -> AppSettings = { it }) {
        runBlocking {
            playlistId = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(playlistId).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { configure(it.copy(activePlaylistId = playlistId, startFullscreen = true)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun focusedText(): String = rule.onAllNodes(isFocused(), useUnmergedTree = false).fetchSemanticsNodes()
        .joinToString { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty() }

    private fun openOptions() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
    }

    /** Options → Channels: the channel list on the playing channel. */
    private fun openChannelList() {
        openOptions()
        repeat(30) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") }
        rule.waitForIdle()
    }

    private fun names(): List<String> = runBlocking { graph.channels.list(playlistId, Category.All).map { it.name } }

    /** Reddit (Cool_Preference4053): an empty group kept the remote stuck; its message takes the focus and Left opens the groups. */
    @Test
    fun anEmptyGroupStillLeadsBackToTheGroups() {
        start { it.copy(lastGroup = Category.remember(Category.Favorites)) }
        openChannelList()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel_empty") }
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("channel_panel_empty").assertIsFocused() }.isSuccess }
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("categories_rail") }
    }

    /** A viewer's email and Reddit: Up on the first channel goes to the last, Down on the last back to the first. */
    @Test
    fun upOnTheFirstChannelGoesToTheLastAndDownBack() {
        start()
        openChannelList()
        val all = names()
        rule.waitUntil(3_000) { focusedText().contains(all.first()) }
        Remote.up()
        rule.waitUntil(3_000) { focusedText().contains(all.last()) }
        Remote.down()
        rule.waitUntil(3_000) { focusedText().contains(all.first()) }
    }

    @Test
    fun withLoopListsOffUpOnTheFirstChannelStaysThere() {
        start { it.copy(wrapLists = false) }
        openChannelList()
        val all = names()
        rule.waitUntil(3_000) { focusedText().contains(all.first()) }
        Remote.up()
        rule.waitForIdle()
        Thread.sleep(500)
        assertTrue(focusedText(), focusedText().contains(all.first()))
    }

    /** Reddit (LAUNCHdano): the option cards go round too. */
    @Test
    fun leftOnTheFirstOptionCardGoesToTheLast() {
        start()
        openOptions()
        repeat(30) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        rule.onNodeWithTag("option_channels").assertIsFocused()
        Remote.left()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("option_settings").assertIsFocused() }.isSuccess }
        Remote.right()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isSuccess }
    }

    /** Reddit (LAUNCHdano): the TV guide opened from the player's options sometimes had no rows. */
    @Test
    fun theGuideOpenedFromThePlayerAlwaysHasItsRows() {
        start()
        repeat(4) {
            openOptions()
            repeat(30) { if (runCatching { rule.onNodeWithTag("option_guide").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
            Remote.ok()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_selected_row") }
            Remote.back() // back to the video (GitHub #63)
            rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_screen") }
            rule.waitForIdle()
        }
    }

    /** A viewer's email: with "OK shows the info bar", OK shows what's on (and not the options). */
    @Test
    fun okShowsTheInfoBarWhenChosen() {
        start { it.copy(okShowsInfo = true) }
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("zap_banner") }
        assertFalse("no options", rule.onAllNodesWithTagExists("options_panel"))
    }

    /** Reddit (LAUNCHdano): Screen off blacks the picture out and the sound goes on; the next key only brings it back. */
    @Test
    fun screenOffLastsUntilAKeyAndThatKeyDoesNothingElse() {
        start()
        openOptions()
        repeat(30) { if (runCatching { rule.onNodeWithTag("option_screen_off").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("screen_off") }
        assertTrue("still playing", graph.player.engine.state.value.isPlaying)
        Remote.ok()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("screen_off") }
        rule.waitForIdle()
        Thread.sleep(500)
        assertFalse("the waking OK opened nothing", rule.onAllNodesWithTagExists("options_panel"))
    }
}

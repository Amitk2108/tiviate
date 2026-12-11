package app.tiviate

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsFocused
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tiviate 0.8.9 on a TV remote: playlists as sections in the groups (owner 11 Dec; LAUNCHdano on Reddit). */
@RunWith(AndroidJUnit4::class)
class Release089Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun addM3u(path: String, name: String): Long = runBlocking {
        val id = graph.playlists.addM3uUrl(name, fixtures.url(path), null, null)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        id
    }

    private fun launch(id: Long) {
        runBlocking { graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun openGuideGroups() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
    }

    /** "All playlists" first, the playlist in use open with its groups (OK closes and opens it), the other one closed. */
    @Test
    fun theGuidesGroupsShowEachPlaylistAsASection() {
        val first = addM3u("/list.m3u", "Fixture")
        val second = addM3u("/flussonic.m3u", "Second")
        launch(first)
        openGuideGroups()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("group_Entertainment") }
        assertTrue(rule.onAllNodesWithTagExists("group_header_all"))
        assertTrue(rule.onAllNodesWithTagExists("group_Recent from all playlists"))
        assertTrue(rule.onAllNodesWithTagExists("group_playlist_$second"))
        assertTrue("the other playlist's groups aren't listed", !rule.onAllNodesWithTagExists("group_Россия"))
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-guide-sections.png").close()

        rule.onNodeWithTag("group_header_$first").activate()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("group_Entertainment") }
        assertTrue("the other playlist stays", rule.onAllNodesWithTagExists("group_playlist_$second"))
        rule.onNodeWithTag("group_header_$first").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("group_Entertainment") }

        // OK on the other playlist switches to it: it opens, the first one closes.
        rule.onNodeWithTag("group_playlist_$second").activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().activePlaylistId } == second }
        // Back on the guide (still open): Left opens the groups again.
        repeat(5) { if (!rule.onAllNodesWithTagExists("guide_groups")) { Remote.left(); rule.waitForIdle() } }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("group_header_$second") && rule.onAllNodesWithTagExists("group_Россия") }
        assertTrue(rule.onAllNodesWithTagExists("group_playlist_$first"))
    }

    /** Recent from all playlists lists what was watched in the other playlist too, newest first. */
    @Test
    fun recentFromAllPlaylistsListsTheOtherPlaylistsChannels() {
        val first = addM3u("/list.m3u", "Fixture")
        val second = addM3u("/flussonic.m3u", "Second")
        runBlocking { graph.db.history().record(second, graph.channels.list(second, app.tiviate.data.Category.All).first().stableKey, nowMs = System.currentTimeMillis(), watchedSec = 5) }
        launch(first)
        openGuideGroups()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("group_Recent from all playlists") }
        rule.onNodeWithTag("group_Recent from all playlists").activate()
        rule.waitUntil(10_000) { rule.textExists("НТВ HD") }
    }

    /** GitHub #83, #84: Right in the channel list goes to the channel's programmes; OK on an aired one plays it from the archive. */
    @Test
    fun rightInTheChannelListGoesToTheChannelsProgrammes() {
        launch(addM3u("/list.m3u", "Fixture"))
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        repeat(30) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") && rule.onAllNodesWithTagExists("channel_programmes") }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_programme_now") }
        Remote.right()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("channel_programme_now").assertIsFocused() }.isSuccess }
        assertTrue("Right didn't open the guide", !rule.onAllNodesWithTagExists("guide_screen"))
        rule.waitForIdle()
        Thread.sleep(400) // the focus frame animates in
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-programmes.png").close()
        // Aurora News keeps 3 days: Up goes to what it aired before, OK plays it from the archive.
        Remote.up()
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(10_000) { graph.player.catchup.value != null }
    }

    /** Back (or Left) in the programmes returns to the channel, not out of the list. */
    @Test
    fun backInTheProgrammesReturnsToTheChannel() {
        launch(addM3u("/list.m3u", "Fixture"))
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        repeat(30) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_programme_now") }
        Remote.right()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("channel_programme_now").assertIsFocused() }.isSuccess }
        Remote.back()
        rule.waitForIdle()
        assertTrue("the list stays open", rule.onAllNodesWithTagExists("channel_panel"))
        assertTrue("the focus is back on a channel", rule.onAllNodes(androidx.compose.ui.test.isFocused() and hasAnyAncestor(hasTestTag("channel_panel"))).fetchSemanticsNodes().isNotEmpty())
    }

    /** The guide's <new/>: a first showing is marked New in the guide's details. */
    @Test
    fun aFirstShowingIsMarkedNew() {
        launch(addM3u("/list.m3u", "Fixture"))
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Aurora News Show 3") }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("programme_new") }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-new.png").close(); Thread.sleep(800)
    }

    /** Record series from a programme's menu books the show's coming airings on that channel. */
    @Test
    fun recordSeriesFromTheProgrammeMenu() {
        val id = addM3u("/list.m3u", "Fixture")
        launch(id)
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Aurora News Show 3") }
        rule.waitForIdle()
        Remote.right() // the next show, still to come
        rule.waitUntil(3_000) { rule.textExists("Aurora News Show 4") }
        rule.waitForIdle()
        Remote.press(android.view.KeyEvent.KEYCODE_MENU)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sheet_record_series") }
        rule.onNodeWithTag("sheet_record_series").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("series_record_dialog") }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-record-series.png").close(); Thread.sleep(800)
        rule.onNode(hasText("Every airing")).activate()
        rule.waitUntil(10_000) {
            runBlocking { graph.settings.settings.first().seriesRecordings.isNotEmpty() && graph.db.recordings().observeAll().first().any { it.title.startsWith("Aurora News Show 4") } }
        }
    }

    /** Discussion #83: Playback's rarely needed options are folded under Advanced. */
    @Test
    fun playbacksAdvancedOptionsAreFoldedAway() {
        launch(addM3u("/list.m3u", "Fixture"))
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_settings") }
        rule.onNodeWithTag("rail_settings").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("section_player") }
        rule.onNodeWithTag("section_player").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_playback_advanced") || rule.onAllNodesWithTagExists("setting_buffer") }
        assertTrue("folded", !rule.onAllNodesWithTagExists("setting_software"))
        runCatching { rule.onNodeWithTag("setting_playback_advanced").performScrollTo() }
        rule.onNodeWithTag("setting_playback_advanced").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_software") }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-advanced.png").close(); Thread.sleep(800)
    }

    /** The player's channel list: the same sections; OK on the open playlist closes it. */
    @Test
    fun thePlayersGroupsShowEachPlaylistAsASection() {
        val first = addM3u("/list.m3u", "Fixture")
        val second = addM3u("/flussonic.m3u", "Second")
        launch(first)
        rule.openCategories()
        val entertainment = hasText("Entertainment") and hasAnyAncestor(hasTestTag("categories_rail"))
        rule.waitUntil(3_000) { rule.onAllNodes(entertainment).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(rule.onAllNodesWithTagExists("rail_header_all"))
        assertTrue(rule.onAllNodesWithTagExists("rail_playlist_$second"))
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-rail-sections.png").close()
        rule.onNodeWithTag("rail_header_$first").activate()
        rule.waitUntil(3_000) { rule.onAllNodes(entertainment).fetchSemanticsNodes().isEmpty() }
        assertTrue(rule.onAllNodesWithTagExists("rail_playlist_$second"))
    }
}

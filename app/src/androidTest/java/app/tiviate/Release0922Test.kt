package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.9.22 on the TV: GitHub #198's side menu (hide and order its entries, Left past the groups, the Back path),
 * discussion #199's sport chips and Reddit's sources from other playlists.
 */
@RunWith(AndroidJUnit4::class)
class Release0922Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun addM3u(path: String, name: String = "Fixture"): Long = runBlocking {
        val id = graph.playlists.addM3uUrl(name, fixtures.url(path), null, null)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        id
    }

    private fun launch(id: Long, configure: (app.tiviate.data.AppSettings) -> app.tiviate.data.AppSettings = { it }) {
        runBlocking { graph.settings.update { configure(it.copy(activePlaylistId = id, startFullscreen = true)) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun settingsNow() = runBlocking { graph.settings.settings.first() }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(600)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
    }

    /** Fullscreen → the guide → its groups → the side menu. */
    private fun openGuideMenu() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        rule.waitForIdle()
    }

    private fun top(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top

    /** GitHub #198: the side menu leaves out the entries hidden, in the viewer's order; TV can't be hidden. */
    @Test
    fun theSideMenuShowsTheViewersEntriesInTheirOrder() {
        launch(addM3u("/list.m3u")) {
            it.copy(
                menuEntries = listOf("rail_recordings", "rail_tv", "rail_search", "rail_assistant", "rail_sports", "rail_radar", "rail_library"),
                hiddenMenuEntries = setOf("rail_assistant", "rail_tv"),
            )
        }
        openGuideMenu()
        shot("side_menu_ordered")
        assertFalse("Ask Tiviate is hidden", rule.onAllNodesWithTagExists("rail_assistant"))
        assertTrue("TV always shows", rule.onAllNodesWithTagExists("rail_tv"))
        assertTrue("Recordings first", top("rail_recordings") < top("rail_tv"))
        assertTrue("then TV, then Search", top("rail_tv") < top("rail_search"))
    }

    /** GitHub #198: Settings → Remote control → Side menu hides an entry with OK; TV stays. */
    @Test
    fun theSideMenuSettingHidesAnEntryButNotTv() {
        launch(addM3u("/list.m3u"))
        rule.openCategories()
        rule.downUntilFocused("Settings") // the last entry; one press more goes round to the first ("Loop lists")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitForIdle()
        rule.onNodeWithTag("section_remote").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_side_menu") }
        rule.onNodeWithTag("setting_side_menu").performScrollTo().activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("menu_row_rail_recordings") }
        rule.onNodeWithTag("menu_row_rail_recordings").activate()
        rule.waitUntil(5_000) { "rail_recordings" in settingsNow().hiddenMenuEntries }
        rule.onNodeWithTag("menu_row_rail_tv").activate()
        rule.waitForIdle()
        Thread.sleep(300)
        assertFalse("TV can't be hidden", "rail_tv" in settingsNow().hiddenMenuEntries)
        shot("side_menu_setting")
    }

    /** GitHub #198: with "Back opens the menus" on, Back in the guide opens the groups, then the menu, then asks to leave. */
    @Test
    fun backOpensTheGroupsThenTheMenuThenAsksToLeave() {
        launch(addM3u("/list.m3u")) { it.copy(backThroughMenus = true) }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        assertFalse(rule.onAllNodesWithTagExists("guide_rail"))
        Remote.back()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        shot("back_path_menu")
        Remote.back()
        rule.waitUntil(3_000) { rule.textExists("Press Back again to exit") }
        assertTrue("still in Tiviate", rule.onAllNodesWithTagExists("guide_screen"))
    }

    /** Off (the default), Back in the guide's groups closes them, as before. */
    @Test
    fun withTheBackPathOffBackClosesTheGroups() {
        launch(addM3u("/list.m3u"))
        openGuideMenu()
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("guide_rail") && rule.onAllNodesWithTagExists("guide_groups") }
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("guide_groups") }
    }

    /** GitHub #198: in fullscreen, Left past the channel list's groups opens the side menu in one step. */
    @Test
    fun leftPastTheGroupsOpensTheSideMenu() {
        launch(addM3u("/list.m3u"))
        rule.openCategories()
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_rail") }
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("rail_tv").assertIsFocused() }.isSuccess }
        shot("left_to_side_menu")
        assertTrue("the channel keeps playing", graph.player.engine.state.value.isPlaying)
    }

    /** Reddit (Winter_Lychee3761): Sources lists the same channel in the viewer's other playlists and plays the one picked. */
    @Test
    fun theSourcesListHasTheChannelInAnotherPlaylist() {
        val first = addM3u("/list.m3u")
        // Its own links: the same link in another playlist isn't a second source (27 Dec).
        addM3u("/list2.m3u", name = "Second")
        launch(first)
        val name = graph.player.current.value?.name
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        repeat(25) { if (!rule.onAllNodesWithTagExists("option_sources")) { Remote.right(); rule.waitForIdle() } }
        rule.onNodeWithTag("option_sources").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sources_dialog") && rule.textExists("Second") }
        shot("sources_other_playlist")
        // Both playlists give the channel the same key: only the link playing is ticked.
        assertTrue("one tick", rule.onAllNodes(hasText("✓"), useUnmergedTree = true).fetchSemanticsNodes().size == 1)
        // The row (its click), not the text inside it.
        rule.onAllNodes(hasText("Second", substring = true) and hasClickAction())[0].activate()
        rule.waitUntil(15_000) { graph.player.playingFrom.value?.playlist?.name == "Second" && graph.player.engine.state.value.isPlaying }
        assertTrue("the same channel", graph.player.current.value?.name == name)
    }

    /** Discussion #199 (DonRQ): Sports has a chip per sport; one shows only that sport's games, All brings back the rest. */
    @Test
    fun sportChipsShowOneSportsGames() {
        launch(addM3u("/list.m3u"))
        openGuideMenu()
        Remote.down() // TV → Sports
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_screen") }
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_kind_basketball") }
        assertTrue(rule.textExists("Beacon Sports Show 3"))
        shot("sports_chips")
        rule.onNodeWithTag("sports_kind_basketball").activate()
        rule.waitUntil(5_000) { !rule.textExists("Beacon Sports Show 3") }
        assertTrue("the basketball game stays", rule.textExists("Beacon Sports Show 7"))
        // No basketball on now: the card above shows the next basketball game, not a blank placeholder.
        rule.waitUntil(3_000) { rule.onAllNodes(hasText("Beacon Sports Show 7"), useUnmergedTree = true).fetchSemanticsNodes().size >= 2 }
        shot("sports_chips_basketball")
        rule.onNodeWithTag("sports_kind_all").activate()
        rule.waitUntil(5_000) { rule.textExists("Beacon Sports Show 3") }
    }
}

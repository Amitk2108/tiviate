package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import app.tiviate.ui.player.RemoteButtons
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The 0.7.3 features on the TV, end to end through the screens. */
@RunWith(AndroidJUnit4::class)
class Release073Test {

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

    /** PR #27: with "repeats as sources" on, the Sources card lists the channel's links and plays the one picked. */
    @Test
    fun theSourcesCardListsTheChannelsLinksAndPlaysThePickedOne() {
        launch(addM3u("/repeats.m3u")) { it.copy(repeatsAsSources = true) }
        rule.waitUntil(5_000) { graph.player.current.value?.name == "News One" }
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        // The card is far along the row: move to it with the remote, as a viewer does.
        repeat(20) { if (!rule.onAllNodesWithTagExists("option_sources")) { Remote.right(); rule.waitForIdle() } }
        rule.onNodeWithTag("option_sources").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sources_dialog") && rule.textExists("Link 2") }
        // Each row reads "Link 2 · Fixture · 180p" since 0.9.9 (discussion #167): part of its text, and the row itself.
        rule.onAllNodes(hasText("Link 2", substring = true) and hasClickAction())[0].activate()
        rule.waitUntil(15_000) { graph.player.engine.currentUrl.orEmpty().endsWith("src=2") && graph.player.engine.state.value.isPlaying }
    }

    private fun settingsNow() = runBlocking { graph.settings.settings.first() }

    /** Fully customisable remote, advanced mode: a double press on Right goes to the next playlist; one press still opens the guide. */
    @Test
    fun aDoublePressOnRightGoesToTheNextPlaylistAndOnePressStillOpensTheGuide() {
        val first = addM3u("/list.m3u")
        val second = addM3u("/repeats.m3u", name = "Second")
        launch(first) { it.copy(remoteAdvanced = true, buttonDoubleActions = mapOf(KeyEvent.KEYCODE_DPAD_RIGHT to RemoteButtons.NEXT_PLAYLIST)) }
        Remote.doublePress(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.waitUntil(5_000) { settingsNow().activePlaylistId == second }
        rule.waitUntil(15_000) { graph.player.current.value?.playlistId == second && graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
    }

    /** A hold has its own action; the button's press keeps what it always did. */
    @Test
    fun aHoldOnTheRedButtonDoesItsOwnAction() {
        launch(addM3u("/list.m3u")) { it.copy(buttonLongActions = mapOf(KeyEvent.KEYCODE_PROG_RED to "option_guide")) }
        Remote.hold(KeyEvent.KEYCODE_PROG_RED)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
    }

    /** The failsafe: Back held 5 seconds gives OK, the arrows and CH± their own keys back; the extra buttons keep theirs. */
    @Test
    fun holdingBackFiveSecondsBringsBackTheNormalKeys() {
        launch(addM3u("/list.m3u")) {
            it.copy(
                remoteAdvanced = true,
                buttonActions = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to RemoteButtons.NOTHING, KeyEvent.KEYCODE_PROG_RED to "option_guide"),
                buttonLongActions = mapOf(KeyEvent.KEYCODE_DPAD_LEFT to RemoteButtons.EXIT),
            )
        }
        Remote.hold(KeyEvent.KEYCODE_BACK, holdMs = 5_500)
        rule.waitUntil(5_000) { !settingsNow().remoteAdvanced }
        val s = settingsNow()
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_RED to "option_guide"), s.buttonActions)
        assertTrue(s.buttonLongActions.isEmpty())
        // OK does what it always did again: the player options.
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
    }

    /** Settings → Remote buttons: advanced mode asks first, with the way back; then OK is listed with press, double press and hold. */
    @Test
    fun advancedModeAsksFirstThenListsOkWithItsThreePresses() {
        launch(addM3u("/list.m3u"))
        rule.openCategories()
        rule.downUntilFocused("Settings") // the last entry
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag("section_remote").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_remote_buttons") }
        rule.onNodeWithTag("setting_remote_buttons").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("remote_buttons") }
        rule.onNodeWithTag("remote_advanced").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("remote_advanced_warning") && rule.textExists("Hold Back for 5 seconds") }
        assertFalse("nothing changes before the viewer agrees", settingsNow().remoteAdvanced)
        rule.onNode(hasText("Turn on")).activate()
        rule.waitUntil(3_000) { settingsNow().remoteAdvanced && rule.onAllNodesWithTagExists("button_row_${KeyEvent.KEYCODE_DPAD_CENTER}") }
        rule.onNodeWithTag("button_row_${KeyEvent.KEYCODE_DPAD_CENTER}").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("button_presses") }
        rule.onNode(hasText("Hold: Default")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("button_actions") }
        rule.onNode(hasText("Info bar")).activate()
        rule.waitUntil(3_000) { settingsNow().buttonLongActions[KeyEvent.KEYCODE_DPAD_CENTER] == RemoteButtons.INFO }
    }

    /**
     * Reddit (Cool_Preference4053): in Remote buttons, Back in a press's list went to Settings instead of one step back,
     * Left took the focus out of the list, and the channel stopped although "Keep the channel playing in Settings" was on.
     */
    @Test
    fun remoteButtonsMenusGoBackOneStepKeepTheFocusAndThePicture() {
        launch(addM3u("/list.m3u")) { it.copy(playInSettings = true) }
        rule.openCategories()
        rule.downUntilFocused("Settings")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag("section_remote").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_remote_buttons") }
        rule.onNodeWithTag("setting_remote_buttons").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("remote_buttons") }
        rule.waitForIdle()
        Remote.ok() // the first button's presses
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("button_presses") }
        rule.waitForIdle()
        Remote.ok() // its press: the actions
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("button_actions") }
        rule.waitForIdle()
        Remote.left()
        rule.waitForIdle()
        assertTrue(
            "Left keeps the focus in the list",
            rule.onAllNodes(isFocused() and hasAnyAncestor(hasTestTag("button_actions")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("button_actions") }
        assertTrue("back to the button's presses", rule.onAllNodesWithTagExists("button_presses"))
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("button_presses") }
        assertTrue("still in Remote buttons", rule.onAllNodesWithTagExists("remote_buttons"))
        assertTrue("the channel plays on", graph.player.engine.state.value.isPlaying)
    }

    /** Reddit (Tokyotree): in fullscreen, Left keeps going: the channel list, the groups, then the other playlists. */
    @Test
    fun leftFromTheGroupsGoesToTheOtherPlaylists() {
        val first = addM3u("/list.m3u")
        val second = addM3u("/repeats.m3u", name = "Second")
        launch(first)
        rule.openCategories()
        Remote.left()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("rail_playlist_$second").assertIsFocused() }.isSuccess }
    }

    /** Reddit (pawdog): in the TV guide's groups, a long Left jumps to the other playlists at the end of the list. */
    @Test
    fun aLongLeftInTheGuidesGroupsJumpsToThePlaylists() {
        val first = addM3u("/list.m3u")
        val second = addM3u("/repeats.m3u", name = "Second")
        launch(first)
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.hold(KeyEvent.KEYCODE_DPAD_LEFT)
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("group_playlist_$second").assertIsFocused() }.isSuccess }
        assertFalse("a hold isn't the short Left (side menu)", rule.onAllNodesWithTagExists("rail_settings") && runCatching { rule.onNodeWithTag("rail_settings").assertIsFocused() }.isSuccess)
    }

    /** Reddit (Mi Box user): Favorites from all playlists lists every enabled playlist's favourites and plays them. */
    @Test
    fun favoritesFromAllPlaylistsListsAndPlaysEachPlaylistsFavorites() {
        val first = addM3u("/list.m3u")
        val second = addM3u("/repeats.m3u", name = "Second")
        runBlocking {
            graph.db.favorites().toggle(second, graph.db.channels().allInPlaylist(second).first { it.name == "Sport Two" }.stableKey, nowMs = 1)
        }
        launch(first)
        rule.openCategories()
        // Renamed "Global favorites" in 0.7.4 (kilbonitz on Reddit: as short as the other groups).
        rule.waitUntil(3_000) { rule.textExists("Global favorites") }
        rule.onNode(hasText("Global favorites")).activate()
        rule.waitUntil(5_000) { rule.textExists("Sport Two") }
        rule.onNode(hasText("Sport Two") and hasClickAction()).activate() // the row, not the preview's title
        rule.waitUntil(15_000) { graph.player.current.value?.playlistId == second && graph.player.engine.currentUrl.orEmpty().endsWith("src=3") }
    }
}

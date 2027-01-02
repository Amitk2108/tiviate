package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.GuideStyle
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The "Classic cable box" guide style: it shows, marks favorites, opens the description on Info and switches off. */
@RunWith(AndroidJUnit4::class)
class CableGuideTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, guideStyle = GuideStyle.CABLE) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Aurora News Show 3") }
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    @Test
    fun theStyleShowsAFavoriteHeartAndSwitchesBack() {
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_cable_top") && rule.onAllNodesWithTagExists("guide_now_time") }
        org.junit.Assert.assertFalse("no hearts yet", rule.onAllNodesWithTagExists("guide_favorite"))
        val channel = graph.player.current.value!!
        runBlocking { graph.channels.toggleFavorite(channel.playlistId, channel.stableKey) }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_favorite") }
        // A picture of the guide for a person to look at; the CI workflow copies it into its log.
        Thread.sleep(1_500)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/cable-guide.png").close()
        Thread.sleep(1_500)
        runBlocking { graph.settings.update { it.copy(guideStyle = GuideStyle.TIVIATE) } }
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_cable_top") && rule.onAllNodesWithTagExists("guide_screen") }
    }

    /** The archive mark, the playing bars and the heart leave less room: the name gets smaller, not cut. */
    @Test
    fun aShortChannelNameIsNotCutByItsMarks() {
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_selected_channel") }
        val channel = graph.player.current.value!!
        runBlocking { graph.channels.toggleFavorite(channel.playlistId, channel.stableKey) }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_favorite") }
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNode(hasText(channel.name) and hasAnyAncestor(hasTestTag("guide_selected_channel")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val name = layouts.single()
        assertEquals("the name ends in …", false, name.hasVisualOverflow || name.isLineEllipsized(name.lineCount - 1))
    }

    private fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private val screen get() = rule.onNodeWithTag("guide_screen").fetchSemanticsNode().boundsInRoot

    @Test
    fun theGuideReachesEveryEdgeOfTheScreen() {
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_cable_footer") && rule.onAllNodesWithTagExists("guide_preview") }
        assertEquals("rows start at the left edge", screen.left, bounds("guide_selected_row").left, 1f)
        assertEquals("rows end at the right edge", screen.right, bounds("guide_selected_row").right, 1f)
        assertEquals("the bar is at the bottom edge", screen.bottom, bounds("guide_cable_footer").bottom, 1f)
        assertEquals("the preview is in the corner", screen.top, bounds("guide_preview").top, 1f)
        assertEquals("the preview is in the corner", screen.right, bounds("guide_preview").right, 1f)
    }

    @Test
    fun sevenChannelsFitUnderThePreview() {
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_cable_footer") && rule.onAllNodesWithTagExists("guide_cable_header") }
        val room = bounds("guide_cable_footer").top - bounds("guide_cable_header").bottom
        assertEquals(7f, room / bounds("guide_selected_row").height, 0.1f)
    }

    /** The preview goes on with the playing channel while the details follow the highlight: each says which it is. */
    @Test
    fun thePreviewNamesThePlayingChannelAndTheDetailsTheHighlightedOne() {
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_preview_channel") }
        val playing = graph.player.current.value!!.name
        rule.onNodeWithTag("guide_preview_channel", useUnmergedTree = true).assertTextContains(playing, substring = true)
        rule.onNodeWithTag("guide_cable_channel", useUnmergedTree = true).assertTextEquals(playing)
        Remote.down()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("guide_cable_channel", useUnmergedTree = true).assertTextEquals("Beacon Sports") }.isSuccess }
        rule.onNodeWithTag("guide_preview_channel", useUnmergedTree = true).assertTextContains(playing, substring = true)
        rule.onAllNodesWithTag("guide_selected_channel", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun theStyleIsChosenInSettings() {
        rule.waitForIdle()
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        rule.openCategories()
        rule.downUntilFocused("Settings")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag("section_appearance").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_guide_style") }
        rule.onNodeWithTag("setting_guide_style").performScrollTo()
        Thread.sleep(1_500)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/cable-settings.png").close()
        Thread.sleep(1_500)
        rule.onNodeWithTag("setting_guide_style").activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first() }.guideStyle == GuideStyle.TIVIATE }
    }

    @Test
    fun infoOpensTheDescription() {
        rule.waitForIdle()
        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("programme_details") }
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("programme_details") && rule.onAllNodesWithTagExists("guide_screen") }
    }

    @Test
    fun theGroupColumnStillOpensWithLeft() {
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_groups") }
        Thread.sleep(800)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/cable-groups.png").close()
        Thread.sleep(1_500)
    }
}

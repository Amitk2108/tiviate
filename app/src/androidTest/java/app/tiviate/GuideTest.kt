package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuideTest {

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
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) } // these flows start from fullscreen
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

    private fun current() = graph.player.current.value?.name

    @Test
    fun guideOpensOnNowAndOkPreviewsThenGoesFullscreen() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        // The guide opens on the playing channel with the programme on air focused.
        rule.waitUntil(5_000) { rule.textExists("Aurora News Show 3") }
        Remote.down()
        Remote.ok() // preview Beacon Sports in the guide
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_screen") }
        Remote.ok() // second OK on the previewed channel: fullscreen
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_screen") && rule.onAllNodesWithTagExists("player_screen") }
    }

    @Test
    fun okOnThePlayingChannelDoesNotReconnect() {
        val before = graph.player.engine.state.value.channelKey
        val starts = graph.player.engine.startCount
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_screen") }
        org.junit.Assert.assertEquals(before, graph.player.engine.state.value.channelKey)
        org.junit.Assert.assertEquals("the stream must not be reopened", starts, graph.player.engine.startCount)
    }

    /** GitHub #63: the guide opened while watching (Right, the Guide key) closes with Back, back to the video. */
    @Test
    fun backFromTheGuideOpenedWhileWatchingReturnsToTheVideo() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("guide_screen") && rule.onAllNodesWithTagExists("player_screen") }
        org.junit.Assert.assertFalse("no exit question", rule.textExists("Press Back again to exit"))
    }

    /** Backing out of the video into the guide, Back twice leaves Tiviate (#63 keeps that way out). */
    @Test
    fun backTwiceFromTheGuideExits() {
        // Fullscreen → the guide (a first Back may only close the channel banner).
        repeat(2) { if (!rule.onAllNodesWithTagExists("guide_screen")) { Remote.back(); rule.waitForIdle() } }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) { rule.textExists("Press Back again to exit") }
        org.junit.Assert.assertTrue("the first Back only asks", rule.onAllNodesWithTagExists("guide_screen"))
        Remote.back()
        rule.waitUntil(5_000) { scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
    }

    /** GitHub #63 (trmdi): "Back in the TV guide returns to the channel" makes Back go between the video and the guide. */
    @Test
    fun withTheSettingBackFromTheGuideReturnsToTheChannel() {
        runBlocking { graph.settings.update { it.copy(guideBackToVideo = true) } }
        repeat(2) { if (!rule.onAllNodesWithTagExists("guide_screen")) { Remote.back(); rule.waitForIdle() } }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("guide_screen") && rule.onAllNodesWithTagExists("player_screen") }
        org.junit.Assert.assertTrue("still playing", graph.player.engine.state.value.isPlaying || graph.player.engine.state.value.isBuffering)
    }

    /** Reddit (LAUNCHdano, 5 Dec 2026): a smaller video preview leaves more of the guide in view. */
    @Test
    fun aSmallerPreviewLeavesMoreRoomForTheGuide() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_preview") }
        rule.waitForIdle()
        val large = rule.onNodeWithTag("guide_preview").fetchSemanticsNode().size.height
        runBlocking { graph.settings.update { it.copy(guideSmallPreview = true) } }
        rule.waitUntil(3_000) { rule.onNodeWithTag("guide_preview").fetchSemanticsNode().size.height < large * 0.75f }
    }

    /** Discussion #107: the preview shows the playing channel's picture quality. */
    @Test
    fun thePreviewShowsThePictureQuality() {
        openGuide()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("guide_preview_quality") }
        val height = graph.player.engine.state.value.videoHeight
        org.junit.Assert.assertTrue(rule.textExists(app.tiviate.ui.player.resolutionLabel(height)))
    }

    /** Reddit (dberthia): the guide has its own text size; its rows grow with it while the app's size stays. */
    @Test
    fun theGuidesOwnFontSizeMakesItsRowsTaller() {
        openGuide()
        val usual = rule.onNodeWithTag("guide_selected_row").fetchSemanticsNode().size.height
        runBlocking { graph.settings.update { it.copy(guideFontSize = app.tiviate.data.FontSize.LARGEST) } }
        rule.waitUntil(5_000) { rule.onNodeWithTag("guide_selected_row").fetchSemanticsNode().size.height > usual * 1.3f }
        org.junit.Assert.assertEquals(app.tiviate.data.FontSize.MEDIUM, runBlocking { graph.settings.settings.first().fontSize })
    }

    /** GitHub #102: with the smaller preview, the programme's picture beside it was bigger than the video itself. */
    @Test
    fun theProgrammePictureIsNeverBiggerThanTheSmallerPreview() {
        // The classic cable box style shows the channel's logo there instead of the programme's picture.
        org.junit.Assume.assumeTrue(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("cable") != "true")
        runBlocking { graph.settings.update { it.copy(guideSmallPreview = true) } }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_preview") }
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("guide_programme_icon") }
        rule.waitForIdle()
        val video = rule.onNodeWithTag("guide_preview").fetchSemanticsNode().size
        val picture = rule.onNodeWithTag("guide_programme_icon").fetchSemanticsNode().size
        org.junit.Assert.assertTrue("picture $picture, video $video", picture.width <= video.width + 1)
    }

    @Test
    fun okOnAnEarlierProgrammePlaysTheChannelAndReturnsToNow() {
        openGuide()
        Remote.down() // Beacon Sports
        Remote.press(android.view.KeyEvent.KEYCODE_MEDIA_REWIND) // two hours back
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
        org.junit.Assert.assertTrue("OK plays the channel, no details dialog", !rule.onAllNodesWithTagExists("programme_details"))
        rule.waitUntil(3_000) { rule.textExists("Beacon Sports Show 3") } // focus back on the programme on air
    }

    @Test
    fun okOnAnAiredProgrammeWithAnArchivePlaysItFromTheArchiveThenBackToLive() {
        openGuide() // on Aurora News, whose playlist entry has a 3-day archive
        // Two hours back (before the guide data starts), then Right: the first programme, which already aired.
        fun focusedOn(title: String) = rule.onAllNodes(
            androidx.compose.ui.test.hasTestTag("guide_focused") and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText(title)),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().isNotEmpty()
        Remote.press(android.view.KeyEvent.KEYCODE_MEDIA_REWIND)
        rule.waitForIdle()
        repeat(4) { if (!focusedOn("Aurora News Show 1") && !focusedOn("Aurora News Show 2")) { Remote.right(); rule.waitForIdle() } }
        org.junit.Assert.assertTrue("focus on a programme that already aired", focusedOn("Aurora News Show 1") || focusedOn("Aurora News Show 2"))
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null && !rule.onAllNodesWithTagExists("guide_screen") }
        val url = graph.player.engine.currentUrl.orEmpty()
        org.junit.Assert.assertTrue("plays the archive link, got $url", url.contains("archive="))
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }

        // Options → Back to live: the channel's own link again.
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("option_live") }
        rule.waitForIdle()
        Remote.left(6)
        repeat(12) { if (runCatching { rule.onNodeWithTag("option_live").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value == null && graph.player.engine.currentUrl == graph.player.current.value?.streamUrl }
    }

    /** A viewer's email (Turkish, 2 Dec): YouTube-like speeds (1.1, 1.15, 1.2) while watching a programme from the archive. */
    @Test
    fun anArchiveProgrammePlaysAtTheSpeedPicked() {
        openGuide()
        fun focusedOn(title: String) = rule.onAllNodes(
            androidx.compose.ui.test.hasTestTag("guide_focused") and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText(title)),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().isNotEmpty()
        Remote.press(android.view.KeyEvent.KEYCODE_MEDIA_REWIND)
        rule.waitForIdle()
        repeat(4) { if (!focusedOn("Aurora News Show 1") && !focusedOn("Aurora News Show 2")) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null && !rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }

        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("option_speed") }
        rule.onNodeWithTag("option_speed").performClick()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("speed_dialog") && rule.textExists("1.15×") }
        rule.onNode(androidx.compose.ui.test.hasText("1.15×")).performClick()
        fun speed(): Float { var s = 0f; androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync { s = graph.player.engine.speed }; return s }
        rule.waitUntil(3_000) { speed() == 1.15f }
    }

    /** GitHub issue #5: Up from the top row reaches the tabs; "This channel" lists its programmes, OK plays one that aired. */
    @Test
    fun upFromTheTopRowReachesThisChannelWhichListsItsProgrammes() {
        openGuide()
        Remote.up()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_tabs_focused") }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_channel_programmes") && rule.textExists("Aurora News Show 2") }
        Remote.down() // into the list, on what is on now
        Remote.up() // the programme before, which aired
        rule.waitUntil(3_000) {
            rule.onAllNodes(
                androidx.compose.ui.test.hasTestTag("guide_programme_selected") and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("Aurora News Show 2")),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isNotEmpty()
        }
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null && !rule.onAllNodesWithTagExists("guide_screen") }
    }

    /** GitHub issue #7: This channel lists the channel playing in the preview, not the top row's (the tabs sit above it). */
    @Test
    fun thisChannelListsThePlayingChannelNotTheTopRow() {
        openGuide()
        Remote.down() // Beacon Sports
        Remote.ok() // preview it
        rule.waitUntil(10_000) { graph.player.current.value?.name == "Beacon Sports" }
        Remote.up() // the top row
        Remote.up() // the tabs
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_channel_programmes") && rule.textExists("Beacon Sports Show 2") }
        org.junit.Assert.assertTrue("not the top row's channel", !rule.textExists("Aurora News Show 2"))
    }

    /** GitHub issue #7: holding OK on any channel offers its programmes. */
    @Test
    fun holdingOkOnAnyChannelOpensItsProgrammes() {
        openGuide()
        Remote.down(2) // Cobalt Movies
        rule.waitForIdle()
        Remote.hold(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sheet_programmes") }
        rule.onNodeWithTag("sheet_programmes").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_channel_programmes") && rule.textExists("Cobalt Movies Show 2") }
    }

    @Test
    fun backLeavesThisChannelForTheTimetable() {
        openGuide()
        Remote.up()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_channel_programmes") }
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("guide_channel_programmes") && rule.onAllNodesWithTagExists("guide_screen") }
    }

    /** GitHub issue #4: after going back (or ahead) in time, Back returns to what is on now instead of offering to exit. */
    @Test
    fun backFromAnEarlierProgrammeReturnsToNowFirst() {
        openGuide()
        Remote.press(android.view.KeyEvent.KEYCODE_MEDIA_REWIND) // two hours back
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) {
            rule.onAllNodes(
                androidx.compose.ui.test.hasTestTag("guide_focused") and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("Aurora News Show 3")),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isNotEmpty()
        }
        org.junit.Assert.assertTrue("still in the guide", rule.onAllNodesWithTagExists("guide_screen"))
        org.junit.Assert.assertTrue("no exit offer yet", !rule.textExists("Press Back again to exit"))
    }

    private fun openGuide() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Aurora News Show 3") } // focused on the programme on air
        rule.waitForIdle()
    }

    @Test
    fun leftOpensGroupsAndOkFiltersTheGuide() {
        openGuide()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        rule.downUntilFocused("Entertainment")
        Remote.ok()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_groups") && rule.textExists("Cobalt Movies") && !rule.textExists("Beacon Sports") }
    }

    /** GitHub #14: holding OK on a group opens its menu (rename, hide, lock…), which stays open when OK is let go. */
    @Test
    fun holdingOkOnAGroupOpensItsMenu() {
        openGuide()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        rule.downUntilFocused("News & Sports")
        Remote.longOk()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sheet_rename_group") }
        Thread.sleep(800)
        org.junit.Assert.assertTrue("the menu stays open after OK is let go", rule.onAllNodesWithTagExists("sheet_rename_group"))
        org.junit.Assert.assertTrue("about the group held", rule.textExists("News & Sports"))
    }

    @Test
    fun leftTwiceReachesSettings() {
        openGuide()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        rule.waitForIdle()
        rule.downToRailSettings()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
    }

    @Test
    fun backClosesTheGroupsColumnFirst() {
        openGuide()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("guide_groups") }
        org.junit.Assert.assertTrue(rule.onAllNodesWithTagExists("guide_screen") && !rule.textExists("Press Back again to exit"))
    }

    /** Reddit (Djjubee): the groups loop as the channel list does: Down on the last group goes to the first, Up on the first to the last. */
    @Test
    fun theGroupsListLoops() {
        openGuide()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        rule.downUntilFocused("Entertainment") // the last group
        Remote.down()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("group_Favorites").assertIsFocused() }.isSuccess }
        Remote.up()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("group_Entertainment").assertIsFocused() }.isSuccess }
    }
}

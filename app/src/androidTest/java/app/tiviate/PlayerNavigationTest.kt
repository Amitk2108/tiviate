package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Player screen behaviour driven only by remote keys, against the local fixture playlist. */
@RunWith(AndroidJUnit4::class)
class PlayerNavigationTest {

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
        runBlocking { graph.settings.update { it.copy(invertChannelKeys = false, okOpensChannelList = false) } }
        scenario.close()
        fixtures.shutdown()
    }

    private fun current() = graph.player.current.value?.name

    @Test
    fun channelDownChangesChannelAndShowsBanner() {
        assertEquals("Aurora News", current())
        Remote.press(KeyEvent.KEYCODE_CHANNEL_DOWN)
        rule.waitUntil(5_000) { current() == "Ember Music" } // CH− = previous channel, wrapping around
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("zap_banner") }
        Remote.press(KeyEvent.KEYCODE_CHANNEL_UP)
        rule.waitUntil(5_000) { current() == "Aurora News" }
    }

    /** Discussion #121 (puxxi2003): with the video in its preview window, the programme's description goes under it, whole. */
    @Test
    fun withThePreviewWindowTheDescriptionGoesUnderTheVideo() {
        runBlocking { graph.settings.update { it.copy(okOpensChannelList = true, listPreview = true, programmesBesideList = true, listShowDescription = true) } }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_programmes") }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_programme_about_wide") && rule.textExists("of Aurora News.") }
        org.junit.Assert.assertFalse("not also at the foot of the programmes", rule.onAllNodesWithTagExists("channel_programme_about"))
    }

    /** GitHub #127 (selivanoff2009): Right on a programme beside the list shows its whole description; Back closes it. */
    @Test
    fun rightOnAProgrammeShowsItsWholeDescription() {
        runBlocking { graph.settings.update { it.copy(okOpensChannelList = true, listPreview = true, programmesBesideList = true, listShowDescription = true) } }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_programmes") && rule.onAllNodesWithTagExists("channel_programme_about_wide") }
        val shell = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        shell.executeShellCommand("screencap -p /sdcard/tiviate-panel-preview.png").close()
        Thread.sleep(800)
        Remote.right() // into the programmes
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("programme_details") }
        shell.executeShellCommand("screencap -p /sdcard/tiviate-programme-details.png").close()
        Thread.sleep(800)
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("programme_details") }
        org.junit.Assert.assertTrue("the list stays", rule.onAllNodesWithTagExists("channel_programmes"))
    }

    /** GitHub issue #10: OK opens the channel list (TiviMate's way) when turned on; holding OK still opens the options. */
    @Test
    fun okCanOpenTheChannelList() {
        runBlocking { graph.settings.update { it.copy(okOpensChannelList = true) } }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        org.junit.Assert.assertTrue("the list, not the options", !rule.onAllNodesWithTagExists("options_panel"))
        Remote.down() // Beacon Sports
        Remote.ok()
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
        if (rule.onAllNodesWithTagExists("channel_panel")) Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("channel_panel") }
        Remote.hold(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
    }

    /** Asked by a viewer coming from TiviMate: channel up and down the other way round. */
    @Test
    fun channelUpAndDownCanBeSwapped() {
        runBlocking { graph.settings.update { it.copy(invertChannelKeys = true) } }
        rule.waitForIdle()
        assertEquals("Aurora News", current())
        Remote.press(KeyEvent.KEYCODE_CHANNEL_DOWN)
        rule.waitUntil(5_000) { current() == "Beacon Sports" } // CH− = next channel now
        Remote.press(KeyEvent.KEYCODE_CHANNEL_UP)
        rule.waitUntil(5_000) { current() == "Aurora News" }
    }

    @Test
    fun leftRightChangeChannelWhenTurnedOnAndTheGuideCanBeTurnedOff() {
        runBlocking { graph.settings.update { it.copy(leftRightZap = true, guideScreen = false) } }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
        Remote.left()
        rule.waitUntil(5_000) { current() == "Aurora News" }
        // Guide turned off: Right and Back keep their guide-less ways, but the playlist has a guide, so its card stays in the
        // options and Back from the guide returns to the channel (Reddit, Vincenz-G, 0.8.9). (The Guide key would open the
        // channel list, but Android TV and Google TV keep that key for the system's own live TV app, so a test can't press it.)
        assertTrue(!rule.onAllNodesWithTagExists("guide_screen"))
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") && rule.onAllNodesWithTagExists("option_guide") }
        rule.onNodeWithTag("option_guide").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_screen") }
        assertTrue("still playing", graph.player.engine.state.value.isPlaying)
    }

    @Test
    fun upChangesToTheNextChannel() {
        assertEquals("Aurora News", current())
        Remote.up()
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("zap_banner") }
    }

    @Test
    fun downOpensTheOptionsPanel() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        rule.onNodeWithTag("option_playpause").assertIsFocused() // the options open on Pause
        assertEquals("Down must not change channel", "Aurora News", current())
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("options_panel") }
    }

    @Test
    fun okOpensThePlayerOptions() {
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        rule.onNodeWithTag("option_playpause").assertIsFocused()
        rule.onNodeWithTag("option_channels").assertExistsCompat()
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("options_panel") }
    }

    @Test
    fun okOpensPanelAndOkTunesFocused() {
        Remote.ok() // options; "Channels" is the first tile
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        Remote.down(2)
        Remote.ok()
        rule.waitUntil(5_000) { current() == "Cobalt Movies" }
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("channel_panel") }
    }

    /** Sam: Left opens the channel list first, the categories with a second Left. */
    @Test
    fun leftOpensTheChannelListThenTheCategories() {
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        org.junit.Assert.assertTrue("the channel list first", !rule.onAllNodesWithTagExists("categories_rail"))
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("categories_rail") }
        rule.waitUntil(3_000) { rule.textExists("Entertainment") }
        rule.onNodeWithText("Entertainment", substring = true, useUnmergedTree = true).assertExistsCompat()
        // Rail order: Search, Sports, All channels, Favorites, Recent, News & Sports, Entertainment, Settings.
        // It opens focused on the current category (All channels).
        rule.downUntilFocused("Entertainment")
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        Remote.ok() // first channel of "Entertainment"
        rule.waitUntil(5_000) { current() == "Cobalt Movies" }
    }

    /** Sam: live TV went on playing behind Settings; it stops there and plays again on the way back. */
    @Test
    fun liveTvStopsBehindSettingsAndPlaysAgainOnTheWayBack() {
        assertEquals("Aurora News", current())
        rule.openCategories()
        rule.downUntilFocused("Settings") // the last entry
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitUntil(5_000) { !graph.player.engine.state.value.isPlaying }
        Remote.back()
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("player_screen") && graph.player.engine.state.value.isPlaying && current() == "Aurora News" }
    }

    @Test
    fun menuOpensTheOptionsPanelAndFavoriteToggles() {
        Remote.menu()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        // Reload sits early among the cards since 0.9.1 (GitHub #84): Favorite is further along.
        repeat(25) { if (runCatching { rule.onNodeWithTag("option_favorite").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        rule.onNodeWithTag("option_favorite").assertIsFocused()
        Remote.ok()
        rule.waitUntil(3_000) { runBlocking { graph.channels.favoriteKeys(graph.player.current.value!!.playlistId).first().isNotEmpty() } }
    }

    @Test
    fun audioDialogListsTwoTracks() {
        rule.waitUntil(10_000) { graph.player.engine.audioTracksOnMain().size == 2 }
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.onNodeWithTag("option_audio").activate()
        rule.waitUntil(3_000) { rule.textExists("English") && rule.textExists("Deutsch") }
    }

    @Test
    fun subtitleDialogHasOffOption() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.onNodeWithTag("option_subtitles").activate()
        rule.waitUntil(3_000) { rule.textExists("Off") }
    }

    @Test
    fun historyRecordsAfterFiveSeconds() {
        Thread.sleep(6_500)
        val pid = graph.player.current.value!!.playlistId
        val recent = runBlocking { graph.db.history().recent(pid).first() }
        assertTrue(recent.any { it.name == "Aurora News" })
    }

    @Test
    fun playPauseKeyPausesAndResumes() {
        Remote.press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        rule.waitUntil(3_000) { graph.player.engine.state.value.isPaused }
        Remote.press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        rule.waitUntil(5_000) { !graph.player.engine.state.value.isPaused && graph.player.engine.state.value.isPlaying }
    }

    @Test
    fun numberKeysTuneChannel() {
        Remote.press(KeyEvent.KEYCODE_4)
        rule.waitUntil(5_000) { current() == "Delta Kids" }
    }

    /** Reddit (r/Tiviate): with "Number favorites 1, 2, 3…" on, in Favorites a number picks the favourite at that place. */
    @Test
    fun numberKeysPickTheFavoriteAtThatPlace() {
        scenario.close()
        runBlocking {
            val pid = graph.settings.settings.first().activePlaylistId!!
            val rows = graph.db.channels().allInPlaylist(pid)
            graph.db.favorites().toggle(pid, rows.first { it.name == "Delta Kids" }.stableKey, nowMs = 1)
            graph.db.favorites().toggle(pid, rows.first { it.name == "Cobalt Movies" }.stableKey, nowMs = 2)
            graph.settings.update { it.copy(numberFavorites = true, lastGroup = "tiviate:favorites") }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.press(KeyEvent.KEYCODE_1) // channel 1 is Aurora News; the 1st favourite is Delta Kids
        rule.waitUntil(5_000) { current() == "Delta Kids" }
    }

    @Test
    fun relaunchResumesLastChannel() {
        Remote.up()
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
        Thread.sleep(500)
        scenario.close()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.player.stop() }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { current() == "Beacon Sports" && graph.player.engine.state.value.isPlaying }
    }

    @Test
    fun backFromFullscreenOpensTheGuide() {
        rule.waitUntil(8_000) { !rule.onAllNodesWithTagExists("zap_banner") } // first Back would only hide the banner
        val starts = graph.player.engine.startCount
        Remote.back()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        assertEquals("the channel keeps playing in the preview", starts, graph.player.engine.startCount)
        assertNotEquals(null, graph)
    }

    /** GitHub #100: Down on the "Unavailable" card stays on its buttons; it moved to the options behind the card. */
    @Test
    fun downStaysOnTheErrorCard() {
        fixtures.failStreams = true
        Remote.up() // tune the next channel: its stream now fails
        rule.waitUntil(20_000) { rule.onAllNodesWithTagExists("error_card") }
        rule.waitForIdle()
        rule.onNodeWithTag("error_retry").assertIsFocused()
        Remote.down()
        rule.waitForIdle()
        rule.onNodeWithTag("error_retry").assertIsFocused()
    }

    @Test
    fun errorCardButtonsAreReachableWithTheRemote() {
        fixtures.failStreams = true
        Remote.up() // tune the next channel: its stream now fails
        rule.waitUntil(20_000) { rule.onAllNodesWithTagExists("error_card") }
        rule.waitForIdle()
        Remote.right()
        rule.waitForIdle()
        assertTrue("Right must not leave for the guide", !rule.onAllNodesWithTagExists("guide_screen"))
        rule.onNodeWithTag("error_next").assertIsFocused()
        Remote.right()
        rule.onNodeWithTag("error_external").assertIsFocused()
        Remote.left()
        Remote.left()
        rule.onNodeWithTag("error_retry").assertIsFocused()
    }


    @Test
    fun idlePanelClosesAfterTheChosenTime() {
        runBlocking { graph.settings.update { it.copy(panelTimeoutSec = 10) } }
        Remote.ok() // options; "Channels" is the first tile
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        // Effect delays run on the test clock, which only moves with frames: move it past the 10 s.
        rule.mainClock.advanceTimeBy(9_000)
        assertTrue("still open before the time is up", rule.onAllNodesWithTagExists("channel_panel"))
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("channel_panel") }
    }

}

private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsCompat() = assertExists()

/** Track lists come from the player, which lives on the main thread. */
fun app.tiviate.player.Media3Engine.audioTracksOnMain(): List<app.tiviate.player.TrackOption> {
    var out: List<app.tiviate.player.TrackOption> = emptyList()
    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync { out = audioTracks() }
    return out
}

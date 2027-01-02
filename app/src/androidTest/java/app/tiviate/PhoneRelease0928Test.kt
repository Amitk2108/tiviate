package app.tiviate

import android.app.UiAutomation
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.toSize
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import app.tiviate.data.AppSettings
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.9.28 on a phone held upright (-e phone true): "Always open channels in another player" from the list (report 429),
 * sheets below an undimmed video (#210), option cards on a narrow screen (#211) and "Fullscreen stays upright" (Reddit).
 */
@RunWith(AndroidJUnit4::class)
class PhoneRelease0928Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        instrumentation.uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(800)
    }

    private fun exists(tag: String) = rule.onAllNodesWithTagExists(tag)

    private fun start(configure: (AppSettings) -> AppSettings = { it }) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { configure(it.copy(activePlaylistId = id)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { exists("phone_channel_0") }
    }

    private fun playFirstChannel() {
        rule.onNodeWithTag("phone_channel_0").performClick()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Aurora News" && graph.player.engine.state.value.isPlaying }
    }

    /** The video's controls → Fullscreen. */
    private fun pressFullscreen() {
        rule.onNodeWithTag("phone_video").performClick()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithContentDescription("Fullscreen").assertExists() }.isSuccess }
        rule.onNodeWithContentDescription("Fullscreen").performClick()
    }

    private fun screenBounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let { Rect(it.positionOnScreen, it.size.toSize()) }

    /** The average brightness (0–255) of the middle of the video, from a screenshot. */
    private fun videoBrightness(): Double {
        val v = screenBounds("phone_video")
        val raw = instrumentation.uiAutomation.takeScreenshot() ?: return 0.0
        val shot = raw.copy(android.graphics.Bitmap.Config.ARGB_8888, false) // a hardware bitmap can't be read pixel by pixel
        raw.recycle()
        var sum = 0.0
        var n = 0
        for (i in 1..9) for (j in 1..5) {
            val c = shot.getPixel((v.left + v.width * i / 10).toInt().coerceIn(0, shot.width - 1), (v.top + v.height * j / 6).toInt().coerceIn(0, shot.height - 1))
            sum += 0.299 * android.graphics.Color.red(c) + 0.587 * android.graphics.Color.green(c) + 0.114 * android.graphics.Color.blue(c)
            n++
        }
        shot.recycle()
        return sum / n
    }

    /** Report 429: with the setting on, a tap on the list hands the channel to another player (Android's list) and Tiviate doesn't play it. */
    @Test
    fun alwaysAnotherPlayerHandsAChannelFromTheListOver() {
        start()
        playFirstChannel()
        runBlocking { graph.settings.update { it.copy(alwaysExternalPlayer = true) } }
        rule.waitUntil(3_000) { graph.settings.latest.alwaysExternalPlayer }
        val starts = graph.player.engine.startCount
        val device = UiDevice.getInstance(instrumentation)
        val us = instrumentation.targetContext.packageName
        rule.onNodeWithTag("phone_channel_2").performClick() // Cobalt Movies
        // No player is remembered yet: Android's "Open with" comes up in front of Tiviate.
        rule.waitUntil(10_000) { device.currentPackageName != us }
        shot("phone_always_external")
        assertNotEquals("not tuned in Tiviate", "Cobalt Movies", graph.player.current.value?.name)
        assertEquals("no stream started here", starts, graph.player.engine.startCount)
        device.pressBack()
        rule.waitUntil(10_000) { device.currentPackageName == us }
        assertNotEquals("Cobalt Movies", graph.player.current.value?.name)
    }

    /** GitHub #210: the Audio sheet starts below the video and leaves it undimmed (compared on a paused picture). */
    @Test
    fun theAudioSheetStartsBelowTheVideoAndLeavesItUndimmed() {
        start()
        playFirstChannel()
        rule.waitUntil(5_000) { exists("phone_action_audio") }
        rule.runOnIdle { graph.player.engine.togglePause() }
        rule.waitUntil(5_000) { graph.player.engine.state.value.isPaused }
        Thread.sleep(800)
        val before = videoBrightness()
        rule.onNodeWithTag("phone_action_audio").performClick()
        rule.waitUntil(5_000) { exists("track_dialog_handle") }
        Thread.sleep(800) // it slides up
        val video = screenBounds("phone_video")
        val sheetTop = screenBounds("track_dialog_handle").top
        assertTrue("the sheet starts at $sheetTop, the video ends at ${video.bottom}", sheetTop >= video.bottom - 1f)
        val after = videoBrightness()
        // A black picture (no decoder on the emulator) can't show a dimming: the screenshot is there to look at.
        if (before > 30) assertTrue("the video isn't dimmed: $before before, $after with the sheet", after > before * 0.85)
        shot("phone_audio_sheet_below_video")
    }

    /** GitHub #210 (trmdi, 29 Dec): the Playlists sheet's dimming reaches the video's bottom edge, as the other sheets' does. */
    @Test
    fun thePlaylistsSheetDimsRightUpToTheVideo() {
        // Two playlists: the chip that opens the sheet shows with more than one.
        runBlocking {
            val second = graph.playlists.addM3uUrl("Second", fixtures.url("/livets.m3u"), null, null)
            graph.playlists.sync(second).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        }
        start()
        playFirstChannel()
        rule.waitUntil(5_000) { exists("phone_playlist_chip") }
        rule.onNodeWithTag("phone_playlist_chip").performClick()
        rule.waitUntil(5_000) { exists("playlist_picker_dim") }
        Thread.sleep(800)
        val video = screenBounds("phone_video")
        val dimTop = screenBounds("playlist_picker_dim").top
        shot("phone_playlists_sheet_dim")
        assertTrue("the dimming starts at $dimTop, the video ends at ${video.bottom}", kotlin.math.abs(dimTop - video.bottom) <= 2f)
    }

    /** GitHub #210 (trmdi, 29 Dec): under the Subtitle sync sheet the screen is dimmed up to the video, as under the other sheets. */
    @Test
    fun theSubtitleSyncSheetDimsUpToTheVideo() {
        start()
        playFirstChannel()
        rule.waitUntil(5_000) { exists("phone_action_subtitle_sync") }
        rule.onNodeWithTag("phone_action_subtitle_sync").performClick()
        rule.waitUntil(5_000) { exists("subtitle_sync_dialog_dim") }
        Thread.sleep(800)
        val video = screenBounds("phone_video")
        val dimTop = screenBounds("subtitle_sync_dialog_dim").top
        shot("phone_subtitle_sync_dim")
        assertTrue("the dimming starts at $dimTop, the video ends at ${video.bottom}", kotlin.math.abs(dimTop - video.bottom) <= 2f)
    }

    /** GitHub #211: upright (Fullscreen stays upright) the option row is narrow: fewer cards than the TV's ten, each wide enough. */
    @Test
    fun optionCardsOnANarrowScreenAreFewerAndWideEnough() {
        start { it.copy(fullscreenUpright = true) }
        playFirstChannel()
        pressFullscreen()
        rule.waitUntil(10_000) { exists("player_screen") && !exists("phone_home") }
        rule.onNodeWithTag("player_screen").performTouchInput { click(center) }
        rule.waitUntil(5_000) { exists("options_panel") }
        Thread.sleep(800)
        shot("phone_option_cards_narrow")
        val card = SemanticsMatcher("an option card") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("option_") == true } and
            hasAnyAncestor(hasTestTag("options_panel"))
        val cards = rule.onAllNodes(card, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("the cards are there", cards.isNotEmpty())
        val width = rule.onNodeWithTag("player_screen").fetchSemanticsNode().size.width
        val whole = cards.count { it.boundsInRoot.left >= -1f && it.boundsInRoot.right <= width + 1f }
        assertTrue("fewer cards than the TV's ten: $whole", whole in 3..9)
        val density = instrumentation.targetContext.resources.displayMetrics.density
        // The stream's chips and the times left the channel's and the programme's names no room (2 Jan 2027).
        for (name in listOf("Aurora News", "Aurora News Show 3")) {
            val dp = rule.onNode(hasText(name) and hasAnyAncestor(hasTestTag("options_panel")), useUnmergedTree = true).fetchSemanticsNode().size.width / density
            assertTrue("$name is $dp dp wide", dp >= 60f)
        }
        // 72 dp a card, less its share of the row's 12 dp edge: 69 dp at least on a 360 dp phone.
        cards.forEach { c ->
            val dp = c.size.width / density
            assertTrue("${c.config.getOrNull(SemanticsProperties.TestTag)} is $dp dp wide", dp >= 68f)
        }
    }

    /** Reddit (kaczi99): with "Fullscreen stays upright" the fullscreen button fills the upright screen; Back returns to the list. */
    @Test
    fun fullscreenStaysUprightAndBackReturnsToTheList() {
        start { it.copy(fullscreenUpright = true) }
        playFirstChannel()
        pressFullscreen()
        rule.waitUntil(10_000) { exists("player_screen") && !exists("phone_home") }
        Thread.sleep(1_000) // a turn sideways would have come by now
        var orientation = 0
        var requested = 0
        scenario!!.onActivity { orientation = it.resources.configuration.orientation; requested = it.requestedOrientation }
        assertEquals("still upright", Configuration.ORIENTATION_PORTRAIT, orientation)
        assertTrue(
            "not turned sideways ($requested)",
            requested !in setOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
        )
        assertTrue("the channel plays on", graph.player.engine.state.value.isPlaying)
        shot("phone_fullscreen_upright")
        // Back closes what's over the picture first, then leaves fullscreen.
        repeat(3) {
            if (!exists("phone_home")) {
                Remote.back()
                rule.waitForIdle()
                Thread.sleep(500)
            }
        }
        rule.waitUntil(10_000) { exists("phone_home") }
        assertEquals("the same channel", "Aurora News", graph.player.current.value?.name)
    }
}

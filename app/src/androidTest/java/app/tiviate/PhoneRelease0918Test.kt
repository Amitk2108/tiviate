package app.tiviate

import android.app.UiAutomation
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.9.18 on a phone (-e phone true): the row below the video (GitHub #190, discussion #189), the names editor and the
 * its own sheet (the fixed code, PR #182, has its own test).
 */
@RunWith(AndroidJUnit4::class)
class PhoneRelease0918Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    private fun launch(ai: Boolean = false) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update {
                it.copy(activePlaylistId = id).let { s -> if (ai) s.copy(aiService = app.tiviate.data.ai.AiService.GROQ, aiKey = "test-key") else s }
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_channel_0") }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(600)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone/$name.png").close()
        Thread.sleep(600)
    }

    @Test
    fun theRowBelowTheVideoIsAboutTheChannelPlaying() {
        launch(ai = true)
        // Channels and TV guide are the bottom bar's: not in the row any more.
        assertFalse(rule.onAllNodesWithTagExists("phone_view_channels"))
        assertFalse(rule.onAllNodesWithTagExists("phone_view_guide"))
        assertTrue(rule.onAllNodesWithTagExists("phone_view_programmes"))
        assertTrue("Ask Tiviate in the bottom bar (#190)", rule.onAllNodesWithTagExists("tab_ask"))
        rule.onNodeWithTag("phone_channel_0").performClick()
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_action_audio") }
        assertTrue(rule.onAllNodesWithTagExists("phone_action_subtitles"))
        assertTrue(rule.onAllNodesWithTagExists("phone_action_quality"))
        shot("0918_row_below_video")
        // #190: the choices open as a sheet here, upright, not in fullscreen.
        rule.onNodeWithTag("phone_action_audio").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("track_dialog") }
        shot("0920_audio_sheet_upright")
        org.junit.Assert.assertEquals("still upright", android.content.res.Configuration.ORIENTATION_PORTRAIT,
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.orientation)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("track_dialog") }

        // This channel, and again back to the channels.
        rule.onNodeWithTag("phone_view_programmes").performClick()
        rule.waitUntil(5_000) { app.tiviate.ui.phone.PhoneHomeView.current == app.tiviate.ui.phone.PhoneView.PROGRAMMES }
        shot("0918_this_channel")
        rule.onNodeWithTag("phone_view_programmes").performClick()
        rule.waitUntil(5_000) { app.tiviate.ui.phone.PhoneHomeView.current == app.tiviate.ui.phone.PhoneView.CHANNELS }

        // Ask Tiviate, one tap away.
        rule.onNodeWithTag("tab_ask").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("assistant_screen") }
        shot("0918_ask_from_the_row")
    }

    @Test
    fun withoutAnAiServiceThereIsNoAskButton() {
        launch()
        assertFalse(rule.onAllNodesWithTagExists("tab_ask"))
    }

    @Test
    fun theNamesEditorOpensAsASheet() {
        launch()
        rule.onNodeWithTag("tab_settings").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("section_playlists") }
        rule.onNodeWithTag("section_playlists").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("playlist_more_0") }
        rule.onNodeWithTag("playlist_more_0").activate() // the playlist's other choices are folded
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("playlist_names_0") }
        rule.onNodeWithTag("playlist_names_0").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("names_apply_0") }
        shot("0918_names_editor_phone")
        rule.onNodeWithTag("names_cancel_0").performClick()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("names_apply_0") }
    }
}

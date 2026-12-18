package app.tiviate

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.StereoUpmixMode
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpmixPlaybackTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test
    fun changeUpmixFromPlaybackSettings() {
        val args = InstrumentationRegistry.getArguments()
        val phone = args.getString("phone") == "true"
        val graph = ApplicationProvider.getApplicationContext<TiviateApp>().graph
        val fixtures = FixtureServer().start()
        try {
            runBlocking {
                val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
                graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
                graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = !phone, stereoUpmixMode = StereoUpmixMode.OFF) }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                if (phone) {
                    rule.waitUntil(20_000) { rule.onAllNodesWithTagExists("tab_settings") }
                    rule.onNodeWithTag("tab_settings").performClick()
                    rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("section_player") }
                    rule.onNodeWithTag("section_player").performClick()
                } else {
                    rule.waitUntil(25_000) { graph.player.engine.state.value.isPlaying }
                    rule.openCategories()
                    rule.downUntilFocused("Settings")
                    Remote.ok()
                    rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("settings_screen") }
                    rule.waitForIdle()
                    rule.downUntilFocused("Playback")
                    Remote.ok()
                    rule.waitForIdle()
                    Remote.right()
                    rule.downUntilFocused("Upmix stereo")
                }
                val modeRow = rule.onNodeWithTag("setting_stereo_upmix")
                if (phone) modeRow.performScrollTo()
                modeRow.assertIsDisplayed()
                fun change(expected: StereoUpmixMode) {
                    if (phone) modeRow.performClick() else Remote.ok()
                    rule.waitUntil(10_000) { runBlocking { graph.settings.settings.first().stereoUpmixMode } == expected }
                    rule.waitForIdle()
                }
                change(StereoUpmixMode.SURROUND)
                rule.onNodeWithTag("setting_rear_level").assertDoesNotExist()
                change(StereoUpmixMode.FULL_STEREO)
                rule.onNodeWithTag("setting_rear_level").assertExists()
                if (phone) {
                    rule.onNodeWithTag("setting_rear_plus").performScrollTo().performClick()
                    rule.waitUntil(10_000) { runBlocking { graph.settings.settings.first().rearSpeakerPercent } == 86 }
                }
                if (args.getString("screenshots") == "true") {
                    Thread.sleep(800)
                    val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
                    ui.executeShellCommand("screencap -p /sdcard/upmix.png").close()
                    Thread.sleep(900)
                }
                if (phone) modeRow.performScrollTo()
                change(StereoUpmixMode.OFF)
                rule.onNodeWithTag("setting_rear_level").assertDoesNotExist()
                Remote.back()
                rule.waitForIdle()
            }
        } finally {
            fixtures.shutdown()
        }
    }
}

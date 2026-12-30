package app.tiviate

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.9.18 on the TV: the new settings rows (volume boost, night mode, info bar transparency, picture subtitles), the
 * names editor in its own window with Apply reached by the remote (Reddit, ariadri), the playing stream's tags in the
 * channel list (discussion #173) and the first screen's "Sync from another device" (Reddit, NoAmoeba3464).
 */
@RunWith(AndroidJUnit4::class)
class Release0918Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private var fixtures: FixtureServer? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    private fun withPlaylist(): Long {
        val server = FixtureServer().start().also { fixtures = it }
        val id = runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", server.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
            id
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        return id
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures?.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(600)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(600)
    }

    private fun openSection(tag: String) {
        rule.openCategories()
        rule.downUntilFocused("Settings") // the last entry; one press more goes round to the first ("Loop lists")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag(tag).activate()
        rule.waitForIdle()
    }

    @Test
    fun theNewRowsChangeTheirSettings() {
        withPlaylist()
        openSection("section_appearance")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_info_bar_transparency") }
        rule.onNodeWithTag("setting_info_bar_transparency").performScrollTo()
        shot("0918_info_bar_transparency")
        rule.onNodeWithTag("setting_info_bar_transparency").activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().infoBarTransparency == 20 } }

        rule.onNodeWithTag("section_player").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_volume_boost") }
        rule.onNodeWithTag("setting_volume_boost").performScrollTo()
        shot("0918_volume_boost_night_mode")
        rule.onNodeWithTag("setting_volume_boost").activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().volumeBoostDb == 3 } }
        rule.onNodeWithTag("setting_night_mode").activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().nightMode } }

        rule.onNodeWithTag("setting_picture_subtitle_shift").performScrollTo()
        shot("0918_picture_subtitles")
        rule.onNodeWithTag("setting_picture_subtitle_shift").activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().pictureSubtitleShift == 5 } }

        // Back on the video, the player built again with the loudness step plays the channel.
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        shot("0918_playing_with_boost")
    }

    @Test
    fun theNamesEditorIsItsOwnWindowAndTheRemoteReachesApply() {
        val id = withPlaylist()
        runBlocking { graph.db.playlists().update(graph.db.playlists().get(id)!!.copy(namePrefixes = "Aurora ")) }
        openSection("section_playlists")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("playlist_more_0") }
        rule.onNodeWithTag("playlist_more_0").activate() // the playlist's other choices are folded
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("playlist_names_0") }
        rule.onNodeWithTag("playlist_names_0").performScrollTo()
        rule.onNodeWithTag("playlist_names_0").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("names_editor_0") }
        shot("0918_names_editor")
        // The focus starts on the prefixes: Down, Down reaches Apply, OK applies it.
        Remote.down(2)
        shot("0918_names_editor_apply_focused")
        Remote.ok()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("names_editor_0") }
        rule.waitUntil(10_000) { runBlocking { graph.db.channels().allInPlaylist(id).any { it.name == "News" } } }
    }

    @Test
    fun theChannelListShowsThePlayingStreamsTags() {
        withPlaylist()
        rule.waitUntil(10_000) { graph.player.engine.state.value.videoHeight > 0 }
        Remote.ok() // the options, then their first card: Channels
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("option_channels") }
        rule.onNodeWithTag("option_channels").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("channel_stream_badges") }
        shot("0918_channel_list_tags")
        assertTrue(rule.onAllNodesWithTagExists("channel_stream_badges"))
    }

    @Test
    fun theFirstScreenOffersSyncFromAnotherDevice() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("welcome_sync") }
        rule.onNodeWithTag("welcome_sync").performScrollTo()
        shot("0918_welcome_sync")
        rule.onNodeWithTag("welcome_sync").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitForIdle()
        shot("0918_welcome_sync_settings")
        assertEquals(true, rule.onAllNodesWithTagExists("section_sync"))
    }
}

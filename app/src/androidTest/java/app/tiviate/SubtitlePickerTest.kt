package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.ChannelEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The fullscreen Subtitles card and its dialog: pick a track, turn it off for one channel, the all-channels switch. */
@RunWith(AndroidJUnit4::class)
class SubtitlePickerTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var playlistId = -1L

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun <T> onMain(block: () -> T): T {
        var value: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value = block() }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    private fun settings() = runBlocking { graph.settings.settings.first() }
    private fun selectedLabel() = onMain { graph.player.engine.textTracks().firstOrNull { it.selected }?.label }

    private fun play(forAll: Boolean) {
        playlistId = runBlocking {
            val id = graph.playlists.addM3uUrl("Subtitles", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update {
                it.copy(
                    activePlaylistId = id, startFullscreen = true, englishSubtitles = false,
                    subtitlesForAll = forAll, preferredTextLanguage = if (forAll) "en" else null,
                )
            }
            id
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitUntil(10_000) { onMain { graph.player.engine.textTracks().isNotEmpty() } }
    }

    private fun openSubtitleDialog() {
        if (!rule.onAllNodesWithTagExists("options_panel")) {
            Remote.down()
            rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        }
        rule.onNodeWithTag("option_subtitles").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("track_dialog") }
        rule.waitForIdle()
    }

    private fun choose(label: String) {
        openSubtitleDialog()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("choice_$label") }
        rule.onNodeWithTag("choice_$label").activate()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("track_dialog") && rule.onAllNodesWithTagExists("options_panel") }
    }

    @Test
    fun theSubtitleCardPicksATrackAndTurnsItOffAgain() {
        play(forAll = false)
        rule.waitUntil(10_000) { onMain { graph.player.engine.textTracks().any { it.label == "English CC" } } }
        assertTrue("starts off", selectedLabel() == null)

        choose("English CC")
        rule.waitUntil(5_000) { selectedLabel() == "English CC" }
        // The options card re-reads the tracks after ExoPlayer's asynchronous switch.
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") && rule.textExists("English CC") }

        choose("Off")
        rule.waitUntil(5_000) { selectedLabel() == null }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") && !rule.textExists("English CC") }
    }

    @Test
    fun choosingOffAChannelKeepsTheGlobalDefaultAndOtherChannelsOn() {
        play(forAll = true)
        rule.waitUntil(10_000) { selectedLabel() == "English CC" }
        val first = graph.player.current.value!!

        choose("Off")
        rule.waitUntil(5_000) { selectedLabel() == null }
        assertTrue("Off for this channel is not a global off switch", settings().subtitlesForAll)
        assertEquals("en", settings().preferredTextLanguage)

        // The next channel still follows the global default.
        val second = runBlocking { graph.db.channels().allInPlaylist(playlistId).sortedBy { it.number }.first { it.id != first.id } }
        tune(second)
        rule.waitUntil(10_000) { selectedLabel() != null }

        // Coming back, this channel's own Off wins.
        tune(first)
        Thread.sleep(1_000)
        assertTrue("Off came back with the channel", selectedLabel() == null)
    }

    @Test
    fun theAllChannelsSwitchTurnsSubtitlesOnAndOffForThisChannel() {
        play(forAll = false)
        openSubtitleDialog()
        rule.onNodeWithTag("picker_toggle").activate()
        rule.waitUntil(5_000) { settings().subtitlesForAll }
        rule.waitUntil(5_000) { selectedLabel() != null }
        assertEquals("en", settings().preferredTextLanguage)

        rule.onNodeWithTag("picker_toggle").activate()
        rule.waitUntil(5_000) { !settings().subtitlesForAll }
        rule.waitUntil(5_000) { selectedLabel() == null }
    }

    private fun tune(channel: ChannelEntity) {
        onMain { graph.player.tune(channel, null) }
        rule.waitUntil(15_000) { graph.player.current.value?.id == channel.id && graph.player.engine.state.value.isPlaying }
        rule.waitUntil(10_000) { onMain { graph.player.engine.textTracks().isNotEmpty() } }
    }
}

package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tiviate 0.8.8 on a TV remote: reports after 0.8.7 (#82, #154 #155, the TOX3 channels without sound). */
@RunWith(AndroidJUnit4::class)
class Release088Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun start(path: String, configure: (AppSettings) -> AppSettings = { it }) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url(path), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { configure(it.copy(activePlaylistId = id, startFullscreen = true)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun focusCard(tag: String) {
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        repeat(30) { if (runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        rule.onNodeWithTag(tag).assertIsFocused()
    }

    private fun openChannelList() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        repeat(30) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") }
        rule.waitForIdle()
    }

    /** Report #152 #153 (TOX3): an HLS playlist that names only the video codec still plays the sound its stream carries. */
    @Test
    fun aStreamWhosePlaylistNamesOnlyItsVideoStillPlaysItsSound() {
        start("/videocodec.m3u") { it.copy(liveRewind = false) }
        rule.waitUntil(20_000) { graph.player.engine.state.value.audioLabel != null }
    }

    /** GitHub #82: after "Back to live" the options keep working: the focus goes to Play/Pause, not to the card that went. */
    @Test
    fun backToLiveLeavesTheFocusOnACardThatWorks() {
        start("/flussonic.m3u") { it.copy(leftToArchive = true) }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("НТВ Show 3") }
        rule.waitForIdle()
        Remote.left()
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(10_000) { graph.player.catchup.value != null && !rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        Remote.down()
        focusCard("option_live")
        Remote.ok()
        rule.waitUntil(10_000) { graph.player.catchup.value == null }
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("option_playpause").assertIsFocused() }.isSuccess }
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.engine.state.value.isPaused }
    }

    /** Reports #154 #155: with "Left goes back to aired programmes" on, Left on a channel with an archive opens what it aired. */
    @Test
    fun leftOnAChannelWithAnArchiveOpensWhatItAired() {
        start("/flussonic.m3u") { it.copy(leftToArchive = true) }
        openChannelList()
        Remote.left()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
    }

    /** …and a held Left still opens the groups. */
    @Test
    fun aHeldLeftOnAChannelWithAnArchiveOpensTheGroups() {
        start("/flussonic.m3u") { it.copy(leftToArchive = true) }
        openChannelList()
        Remote.hold(KeyEvent.KEYCODE_DPAD_LEFT, 1_000)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("categories_rail") }
    }
}

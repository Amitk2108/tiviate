package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub issue #16: an EDEM channel's archive is a list the player reads as live; it must play from the programme's start, not "now". */
@RunWith(AndroidJUnit4::class)
class EdemArchiveTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("EDEM", fixtures.url("/edem.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, leftToArchive = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    /** From the guide, the programme before the one on air, from the archive. */
    private fun playTheProgrammeBefore() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Первый канал HD Show 3") } // on air
        rule.waitForIdle()
        Remote.left()
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null && !rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying && graph.player.engine.currentUrl.orEmpty().contains("?utc=") }
    }

    private fun position(): Long {
        var at = -1L
        InstrumentationRegistry.getInstrumentation().runOnMainSync { at = graph.player.engine.seekInfo()?.positionMs ?: -1L }
        return at
    }

    @Test
    fun anArchiveTheServerHandsAsALiveListPlaysFromItsStart() {
        playTheProgrammeBefore()
        val at = position()
        assertTrue("plays from the programme's start, not the end of the list (at $at ms)", at in 0..30_000)
    }

    /** GitHub #53: in the archive Left/Right skip back and ahead by the step set in Settings, and it plays on. */
    @Test
    fun leftAndRightSkipInTheArchive() {
        runBlocking { graph.settings.update { it.copy(archiveSkipSec = 30) } }
        playTheProgrammeBefore()
        rule.waitForIdle()
        val start = position()
        Remote.right()
        rule.waitUntil(5_000) { position() >= start + 25_000 }
        assertFalse("Right skips, it doesn't open the guide", rule.onAllNodesWithTagExists("guide_screen"))
        Remote.right()
        Remote.right()
        rule.waitUntil(5_000) { position() >= start + 85_000 }
        Remote.left()
        rule.waitUntil(5_000) { position() in (start + 50_000)..(start + 80_000) }
        assertFalse("Left skips, it doesn't open the channel list", rule.onAllNodesWithTagExists("channel_panel"))
        val settled = runCatching { rule.waitUntil(15_000) { graph.player.engine.state.value.let { it.isPlaying && !it.isBuffering } } }.isSuccess
        val state = graph.player.engine.state.value
        assertTrue("plays again after skipping: $state at ${position()} ms\n${app.tiviate.data.EventLog.text().takeLast(1_500)}", settled)
        assertTrue("plays on after skipping (issue ${state.issue}, retrying ${state.retrying})", state.issue == null && state.retrying == 0)
        assertTrue("still the archive", graph.player.catchup.value != null)
    }
}

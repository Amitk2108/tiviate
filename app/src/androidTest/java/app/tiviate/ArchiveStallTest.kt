package app.tiviate

import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * GitHub #105 (iLook, reports 239–257): the archive-…m3u8 link answered with a list that never loaded, and only that link
 * was tried again; the server's timeshift link worked. An archive link that never starts gives way to the next form.
 */
@RunWith(AndroidJUnit4::class)
class ArchiveStallTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        runBlocking { graph.settings.update { it.copy(stuckRestartSec = 20) } }
        fixtures.shutdown()
    }

    private fun focusedOn(title: String) = rule.onAllNodes(hasTestTag("guide_focused") and hasAnyDescendant(hasText(title)), useUnmergedTree = true)
        .fetchSemanticsNodes().isNotEmpty()

    @Test
    fun anArchiveLinkThatNeverStartsGivesWayToTheNextForm() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Stalls", fixtures.url("/stallarch.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, leftToArchive = true, stuckRestartSec = 5) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("НТВ Show 3") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { focusedOn("НТВ Show 2") }
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null }
        // archive-… hangs (5 s), index-… is unknown, timeshift_abs-… plays.
        rule.waitUntil(40_000) { graph.player.engine.state.value.isPlaying && graph.player.engine.currentUrl.orEmpty().contains("/channel/stall1/timeshift_abs-") }
        assertTrue("the hang was noted", app.tiviate.data.EventLog.text().contains("never started; next:"))
        assertTrue("still the archive, not live", graph.player.catchup.value != null)
    }
}

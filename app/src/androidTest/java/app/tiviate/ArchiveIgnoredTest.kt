package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #31 (Markíza): a server that ignores the archive request answers with live TV; Tiviate plays the channel live and says so. */
@RunWith(AndroidJUnit4::class)
class ArchiveIgnoredTest {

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

    @Test
    fun anArchiveTheServerIgnoresPlaysLiveAndSaysSo() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Ignores", fixtures.url("/ignores.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, leftToArchive = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        // From the guide, the programme before the one on air, "from the archive".
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Первый канал HD Show 3") }
        rule.waitForIdle()
        Remote.left()
        rule.waitForIdle()
        Remote.ok()
        // "programme", or "program" where the TV is set to US English.
        rule.waitUntil(20_000) { rule.textExists("the channel's server sent live TV") }
        rule.waitUntil(10_000) { graph.player.catchup.value == null && graph.player.engine.state.value.isPlaying }
    }
}

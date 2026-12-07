package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.Logs
import app.tiviate.data.Reports
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #67 (a Philips TV): the question after a crash showed over the guide with nothing highlighted, so the remote couldn't answer it. */
@RunWith(AndroidJUnit4::class)
class CrashOfferTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
        Reports.relay = Reports.RELAY
    }

    @Test
    fun theCrashQuestionOverTheGuideTakesTheRemote() {
        Reports.relay = fixtures.url("/").trimEnd('/') // never the real relay from a test
        val app = ApplicationProvider.getApplicationContext<TiviateApp>()
        Logs.keepCrash(app.filesDir, IllegalStateException("test crash"), version = "0.8.1", atMs = 0)
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = false) } // opens on the guide
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("crash_offer") && rule.onAllNodesWithTagExists("guide_screen") }
        Thread.sleep(3_000) // the guide behind has loaded and asked for the focus too
        rule.waitForIdle()
        rule.onNodeWithTag("choice_Send to the developer").assertIsFocused()
        repeat(4) { if (!rule.textExists("Not now") || runCatching { rule.onNodeWithTag("choice_Not now").assertIsFocused() }.isFailure) Remote.down() }
        rule.onNodeWithTag("choice_Not now").assertIsFocused()
        Remote.ok()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("crash_offer") }
        assertTrue("no report was sent", fixtures.reports.isEmpty())
    }
}

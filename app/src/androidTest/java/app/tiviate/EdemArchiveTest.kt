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

    @Test
    fun anArchiveTheServerHandsAsALiveListPlaysFromItsStart() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Первый канал HD Show 3") } // on air
        rule.waitForIdle()
        Remote.left()
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null && !rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying && graph.player.engine.currentUrl.orEmpty().contains("?utc=") }
        var at = -1L
        InstrumentationRegistry.getInstrumentation().runOnMainSync { at = graph.player.engine.seekInfo()?.positionMs ?: -1L }
        assertTrue("plays from the programme's start, not the end of the list (at $at ms)", at in 0..30_000)
    }
}

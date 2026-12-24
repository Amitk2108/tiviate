package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.23 on the TV: GitHub #174's server that refuses the player's User-Agent. */
@RunWith(AndroidJUnit4::class)
class Release0923Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    /**
     * GitHub #174 (zzq12345, Phoenix TV): a ".php" link whose server sends a page asking for its app to an "ExoPlayerLib"
     * User-Agent plays once it is asked without that word.
     */
    @Test
    fun aServerThatRefusesThePlayersAgentPlaysWithoutIt() {
        val id = runBlocking {
            val id = graph.playlists.addM3uUrl("Agent", fixtures.url("/agent.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            id
        }
        runBlocking { graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        assertTrue("the log says why", app.tiviate.data.EventLog.text().contains("once more without \"ExoPlayerLib\""))
    }
}

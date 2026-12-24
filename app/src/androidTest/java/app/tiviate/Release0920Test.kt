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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.20 on the TV: "Every sound track on HLS channels" never leaves a channel unplayable. */
@RunWith(AndroidJUnit4::class)
class Release0920Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private var fixtures: FixtureServer? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures?.shutdown()
    }

    @Test
    fun withEverySoundTrackOnAnHlsChannelStillPlays() {
        val server = FixtureServer().start().also { fixtures = it }
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", server.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, hlsAllAudio = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        assertTrue(graph.player.engine.state.value.audioLanguages.isNotEmpty())
    }
}

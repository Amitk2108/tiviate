package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * ClearKey channels whose playlist names a licence server answering the way playlist players read it (0.9.5): plain
 * "kid:key" hex, or {"kid":"key"} to a GET only. Android's ClearKey takes neither as it comes, and said "This channel's
 * protection couldn't be unlocked".
 */
@RunWith(AndroidJUnit4::class)
class ClearKeyServerTest {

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

    private fun decrypts(path: String) {
        runBlocking {
            graph.playlists.playlists.first().forEach { graph.playlists.delete(it.id) }
            val id = graph.playlists.addM3uUrl("Keys", fixtures.url(path), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitUntil(5_000) { graph.player.engine.state.value.videoWidth == 320 } // decrypted pictures
        assertEquals(null, graph.player.engine.state.value.issue)
    }

    @Test
    fun aKeyServerAnsweringPlainHexUnlocksTheChannel() {
        decrypts("/ckhex.m3u")
        assertTrue(fixtures.keyRequests.toList().toString(), fixtures.keyRequests.isNotEmpty())
    }

    @Test
    fun aKeyServerTakingOnlyAGetUnlocksTheChannel() {
        decrypts("/ckget.m3u")
        assertTrue(fixtures.keyRequests.toList().toString(), "GET" in fixtures.keyRequests)
    }
}

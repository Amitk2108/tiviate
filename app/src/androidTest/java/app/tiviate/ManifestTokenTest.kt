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
 * An email (16 Dec): Jio channels such as Star Plus said "Your provider denied access" (403) but played in TiviMate. The
 * playlist's link redirects to the CDN's manifest with a token, and the manifest's relative segments need it too.
 */
@RunWith(AndroidJUnit4::class)
class ManifestTokenTest {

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
    fun aJioChannelThroughAProxyPlaysWithItsTokenOnEverySegment() {
        runBlocking {
            graph.playlists.playlists.first().forEach { graph.playlists.delete(it.id) }
            val id = graph.playlists.addM3uUrl("Jio", fixtures.url("/jio.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitUntil(5_000) { graph.player.engine.state.value.videoWidth == 320 } // decrypted pictures
        assertEquals(null, graph.player.engine.state.value.issue)
        val requests = fixtures.jioRequests.toList()
        assertTrue("segments asked: $requests", requests.any { it.endsWith(".m4s") })
        assertTrue("every request had the token: $requests", requests.none { it.endsWith("(no token)") })
    }
}

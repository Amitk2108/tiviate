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

/**
 * Channels whose server wants a cookie (0.9.5): from the playlist's #EXTHTTP line, from Kodi's "link|Cookie=…", or one
 * the server set itself. Each stream answers 403 without its cookie, as such providers do ("Your provider denied access").
 */
@RunWith(AndroidJUnit4::class)
class PlaylistHeadersTest {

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

    private fun plays(path: String, guard: String) {
        runBlocking {
            graph.playlists.playlists.first().forEach { graph.playlists.delete(it.id) }
            val id = graph.playlists.addM3uUrl("Headers", fixtures.url(path), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        val asked = fixtures.guarded.toList()
        assertTrue("segments: $asked", asked.count { it == guard } >= 3)
        assertTrue("never refused: $asked", asked.none { it.endsWith("(refused)") })
    }

    @Test
    fun theCookieFromExthttpGoesWithEveryRequest() = plays("/h1.m3u", "guard-x")

    @Test
    fun headersAfterTheLinksPipeGoWithEveryRequest() = plays("/h2.m3u", "guard-y")

    @Test
    fun aCookieTheServerSetComesBackWithTheStream() = plays("/h3.m3u", "guard-s")
}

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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Report #234 (gilvicentefc): Full HD live channels looped, opened again every 20 to 40 seconds with no error. Their server
 * gives a live stream a made-up length, so Media3 went to that "end" to measure the stream, on a second connection the server
 * answered with the live stream from its start, and it never played until the watchdog started over.
 */
@RunWith(AndroidJUnit4::class)
class LiveLengthTest {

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
    fun aLiveChannelWithAMadeUpLengthPlaysOnOneConnection() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("FHD Live", fixtures.url("/madeup.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        assertEquals("one connection, never sent to the stream's end", listOf("none"), fixtures.liveRanges.toList())
        assertEquals(1, graph.player.engine.startCount)
    }
}

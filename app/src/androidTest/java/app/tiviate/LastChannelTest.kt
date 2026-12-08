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

/** GitHub #70: the channel watched last plays again at start, also a favourite from another playlist. */
@RunWith(AndroidJUnit4::class)
class LastChannelTest {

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
    fun aFavouriteFromAnotherPlaylistPlaysAgainAtStart() {
        val other = runBlocking {
            val main = graph.playlists.addM3uUrl("Main", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(main).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val second = graph.playlists.addM3uUrl("Second", fixtures.url("/flussonic.m3u"), null, null)
            graph.playlists.sync(second).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val ntv = graph.channels.byNumber(second, 1)!!
            graph.settings.update { it.copy(activePlaylistId = main, startFullscreen = true, lastChannelKey = ntv.stableKey, lastChannelPlaylistId = second) }
            second
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.current.value != null }
        assertEquals("НТВ HD", graph.player.current.value?.name)
        assertEquals(other, graph.player.current.value?.playlistId)
    }

    @Test
    fun theChannelTunedLastIsSavedWithItsPlaylist() {
        val second = runBlocking {
            val main = graph.playlists.addM3uUrl("Main", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(main).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val second = graph.playlists.addM3uUrl("Second", fixtures.url("/flussonic.m3u"), null, null)
            graph.playlists.sync(second).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = main, startFullscreen = true) }
            second
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.current.value != null }
        val ntv = runBlocking { graph.channels.byNumber(second, 1)!! }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.player.tune(ntv, null) }
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().let { it.lastChannelKey == ntv.stableKey && it.lastChannelPlaylistId == second } } }
    }
}

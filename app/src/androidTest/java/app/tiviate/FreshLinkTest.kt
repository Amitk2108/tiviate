package app.tiviate

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #240 (trmdi): a channel whose link expired starts by itself once its list, loaded again, has a new one. */
@RunWith(AndroidJUnit4::class)
class FreshLinkTest {
    @Test
    fun anExpiredLinkIsReplacedFromTheList() {
        val fixtures = FixtureServer().start()
        val graph = ApplicationProvider.getApplicationContext<TiviateApp>().graph
        runBlocking {
            val id = graph.playlists.addM3uUrl("Rotating", fixtures.url("/rotating.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.db.playlists().markSynced(id, System.currentTimeMillis() - 40 * 60_000L, null)
            val key = graph.db.channels().allInPlaylist(id).single().also { assertTrue(it.streamUrl, "/expired/" in it.streamUrl) }.stableKey
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, lastChannelKey = key) }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            val until = System.currentTimeMillis() + 60_000
            while (!graph.player.engine.state.value.isPlaying && System.currentTimeMillis() < until) Thread.sleep(200)
            assertTrue("plays from the new link", graph.player.engine.state.value.isPlaying)
        }
        fixtures.shutdown()
    }
}

package app.tiviate

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Report 874: a live channel whose sound is stamped a minute behind its picture never started. */
@RunWith(AndroidJUnit4::class)
class SoundBehindTest {
    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    @Test
    fun theChannelPlays() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Live", fixtures.url("/behind.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val first = graph.db.channels().allInPlaylist(id).first()
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, lastChannelKey = first.stableKey) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val from = System.currentTimeMillis()
        while (System.currentTimeMillis() - from < 25_000 && !graph.player.engine.state.value.isPlaying) Thread.sleep(200)
        val took = System.currentTimeMillis() - from
        assertTrue("not playing after $took ms", graph.player.engine.state.value.isPlaying)
        assertTrue("it took $took ms", took < 18_000)
        Thread.sleep(4_000)
        assertTrue("it stopped again", graph.player.engine.state.value.isPlaying)
    }
}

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.29: the second player (mpv) takes a live channel by hand and gives it back, on a real TV image. */
@RunWith(AndroidJUnit4::class)
class SecondPlayerTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            // A plain live MPEG-TS channel: the second player takes live channels only (the fixture HLS ones end, like films).
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/livets.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.current.value != null && graph.player.engine.state.value.isPlaying }
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    @Test
    fun aChannelMovesToTheSecondPlayerAndBack() {
        val engine = graph.player.engine
        var moved: Boolean? = null
        onMain { moved = engine.switchPlayer() }
        assertEquals("Options → Player moved the channel to mpv", true, moved)
        rule.waitUntil(20_000) { engine.onSecondPlayer && engine.state.value.isPlaying }
        var stats: app.tiviate.player.PlaybackStats? = null
        onMain { stats = engine.stats() }
        assertEquals("mpv", stats?.engine)
        assertTrue("mpv reads the picture: ${stats}", (stats?.width ?: 0) > 0)
        Thread.sleep(3_000) // a moment on screen, for a look at the picture

        onMain { moved = engine.switchPlayer() }
        assertEquals("back with the usual player", false, moved)
        rule.waitUntil(20_000) { !engine.onSecondPlayer && engine.state.value.isPlaying }
        onMain { stats = engine.stats() }
        assertEquals("Media3", stats?.engine)
        assertFalse(engine.onSecondPlayer)
    }
}

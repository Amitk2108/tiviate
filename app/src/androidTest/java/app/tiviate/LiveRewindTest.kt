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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Rewind live TV (Tevium idea, 0.7.4): a plain live MPEG-TS channel, which can't go back by itself, gets a rewind window. */
@RunWith(AndroidJUnit4::class)
class LiveRewindTest {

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

    private fun <T> onMain(block: () -> T): T {
        var out: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { out = block() }
        @Suppress("UNCHECKED_CAST") return out as T
    }

    private fun launch(rewind: Boolean) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Live TS", fixtures.url("/livets.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, liveRewind = rewind) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
    }

    @Test
    fun withRewindOnAPlainLiveChannelCanGoBack() {
        launch(rewind = true)
        rule.waitUntil(20_000) { onMain { graph.player.engine.seekInfo() }?.let { it.live && it.durationMs >= 4_000 } == true }
        val before = onMain { graph.player.engine.seekInfo()!!.positionMs }
        // Playing on its own is the live picture; moved back, it's behind (the Live button and Back to live show).
        assertTrue("live at first", !onMain { graph.player.engine.seekInfo()!!.rewound })
        onMain { graph.player.engine.seekBy(-3_000) }
        rule.waitUntil(5_000) { onMain { graph.player.engine.seekInfo()!!.positionMs } < before - 1_000 }
        assertTrue("behind after going back", onMain { graph.player.engine.seekInfo()!!.rewound })
        assertTrue("kept on the device", java.io.File(ApplicationProvider.getApplicationContext<TiviateApp>().cacheDir, "live/live.m3u8").exists())
    }

    @Test
    fun withRewindOffThePlainChannelPlaysAsBefore() {
        launch(rewind = false)
        Thread.sleep(2_000)
        assertTrue("no window to go back in", onMain { graph.player.engine.seekInfo() } == null)
    }
}

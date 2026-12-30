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

    /** Reports 489 and 496: an mpv that hung kept the picture's surface, and every channel after it was "unsupported format". */
    @Test
    fun aSecondPlayerThatHangsGivesTheScreenBack() {
        val engine = graph.player.engine
        onMain { engine.switchPlayer() }
        rule.waitUntil(20_000) { engine.onSecondPlayer && engine.state.value.isPlaying }
        onMain { engine.hangSecondPlayer(60_000) }
        onMain { engine.switchPlayer() }
        var shown = 0
        rule.waitUntil(20_000) { onMain { shown = engine.pictureCounts()?.second ?: 0 }; engine.state.value.issue != null || shown >= 50 }
        assertEquals("the usual player shows the channel: $shown pictures\n${app.tiviate.data.EventLog.text().takeLast(900)}", null, engine.state.value.issue)
        assertTrue(shown >= 50)
    }

    /**
     * Report 480: a channel given to mpv came back with the app on the usual player, as the picture's surface wasn't there
     * yet when it started ("The second player can't start: no video surface"). It waits for the surface now.
     */
    @Test
    fun aChannelGivenToTheSecondPlayerComesBackOnItWithTheApp() {
        val engine = graph.player.engine
        onMain { engine.switchPlayer() }
        rule.waitUntil(20_000) { engine.onSecondPlayer && engine.state.value.isPlaying }
        scenario?.close() // the app leaves the screen: the channel stops
        rule.waitUntil(10_000) { !engine.state.value.isPlaying }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { engine.state.value.isPlaying }
        assertTrue("back on mpv, the player chosen for the channel", engine.onSecondPlayer)
    }

    /**
     * Phones, "Keep playing in the background": mpv's sound goes on after Home (its picture put away), and the app answers
     * on its screen's thread meanwhile.
     */
    @Test
    fun keepPlayingInTheBackgroundKeepsTheSecondPlayersSound() {
        org.junit.Assume.assumeTrue("phones only", app.tiviate.ui.forcedFormFactor != app.tiviate.ui.FormFactor.TV)
        runBlocking { graph.settings.update { it.copy(backgroundPlayback = true) } }
        val engine = graph.player.engine
        onMain { engine.switchPlayer() }
        rule.waitUntil(20_000) { engine.onSecondPlayer && engine.state.value.isPlaying }
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressHome()
        Thread.sleep(4_000)
        val answered = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post { answered.countDown() }
        assertTrue("the app's screen thread answers", answered.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("mpv still plays in the background", engine.onSecondPlayer && engine.state.value.isPlaying)
    }

    /** The picture moves into the guide's preview and back to fullscreen while mpv plays: mpv keeps it, the app answers. */
    @Test
    fun theSecondPlayerFollowsThePictureIntoTheGuideAndBack() {
        org.junit.Assume.assumeTrue("TVs: Right opens the guide", app.tiviate.ui.forcedFormFactor == app.tiviate.ui.FormFactor.TV)
        val engine = graph.player.engine
        onMain { engine.switchPlayer() }
        rule.waitUntil(20_000) { engine.onSecondPlayer && engine.state.value.isPlaying }
        rule.waitUntil(20_000) {
            if (!rule.onAllNodesWithTagExists("guide_screen")) Remote.right()
            rule.onAllNodesWithTagExists("guide_screen")
        }
        rule.waitUntil(15_000) { engine.onSecondPlayer && engine.state.value.isPlaying }
        Thread.sleep(1_500)
        Remote.back()
        rule.waitUntil(10_000) { !rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(15_000) { engine.onSecondPlayer && engine.state.value.isPlaying }
        var stats: app.tiviate.player.PlaybackStats? = null
        onMain { stats = engine.stats() }
        assertEquals("mpv", stats?.engine)
    }
}

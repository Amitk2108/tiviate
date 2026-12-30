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
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The last picture stays while the next channel loads (Reddit, Beneficial_Pool7643). */
@RunWith(AndroidJUnit4::class)
class Release162Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val engine get() = graph.player.engine

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    /** Two plain channels, the first one playing; then the other is tuned. */
    private fun switchChannel(blackOnSwitch: Boolean) {
        val id = runBlocking {
            val id = graph.playlists.addM3uUrl("Live", fixtures.url("/livets2.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, blackOnSwitch = blackOnSwitch) }
            id
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { engine.state.value.isPlaying && engine.state.value.videoWidth > 0 }
        rule.waitForIdle()
        val other = runBlocking { graph.db.channels().allInPlaylist(id) }.first { it.stableKey != graph.player.current.value?.stableKey }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.player.tune(other, null) }
    }

    @Test
    fun theLastPictureStaysUntilTheNextChannelsFirst() {
        var seen: app.tiviate.player.HeldPicture? = null
        switchChannel(blackOnSwitch = false)
        rule.waitUntil(5_000) { engine.heldPicture.value?.also { seen = it } != null }
        assertEquals("the channel left: its own size", 320 to 180, seen!!.width to seen!!.height)
        rule.waitUntil(15_000) { engine.state.value.isPlaying && engine.heldPicture.value == null }
    }

    @Test
    fun blackScreenWhileSwitchingStillGivesBlack() {
        switchChannel(blackOnSwitch = true)
        repeat(20) { assertNull(engine.heldPicture.value); Thread.sleep(50) }
    }
}

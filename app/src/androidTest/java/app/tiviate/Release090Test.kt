package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tiviate 0.9.0 on a TV remote: the fixes for GitHub #86, #87 and #88. */
@RunWith(AndroidJUnit4::class)
class Release090Test {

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

    private fun play(path: String, name: String) {
        runBlocking {
            val id = graph.playlists.addM3uUrl(name, fixtures.url(path), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun <T> onMain(block: () -> T): T {
        var value: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value = block() }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    /** GitHub #88: Full HD (1080i) H.264 with MPEG Layer 2 sound and an AC3 track plays, with its sound decoded. */
    @Test
    fun aFullHdChannelWithMpegLayer2SoundPlaysWithSound() {
        play("/fhdmp2.m3u", "FHD")
        val engine = graph.player.engine
        rule.waitUntil(10_000) { onMain { engine.stats().audioCodec } != null }
        val stats = onMain { engine.stats() }
        assertNotNull("a decoder took the sound: $stats", stats.audioCodec)
        assertEquals(1080, stats.height)
        assertEquals(null, engine.state.value.issue)
    }

    /** GitHub #87: Reload in the options starts the stream again, without zapping away and back. */
    @Test
    fun reloadInTheOptionsStartsTheChannelAgain() {
        play("/list.m3u", "Fixture")
        val channel = graph.player.current.value
        val starts = graph.player.engine.startCount
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_reload").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(15_000) { graph.player.engine.startCount > starts && graph.player.engine.state.value.isPlaying }
        assertEquals("the same channel", channel?.id, graph.player.current.value?.id)
    }

    /** Discussion #20 (Skmlog): "Largest" text, with guide rows tall enough for it. */
    @Test
    fun theLargestTextGetsTallerGuideRows() {
        runBlocking { graph.settings.update { it.copy(fontSize = app.tiviate.data.FontSize.LARGEST) } }
        play("/list.m3u", "Fixture")
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_selected_row") }
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-largest.png").close()
        Thread.sleep(800)
        val row = rule.onNodeWithTag("guide_selected_row").fetchSemanticsNode().boundsInRoot
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        assertTrue("row ${row.height / density} dp", row.height / density >= 80f)
    }

    /** GitHub #86: the channel playing when Tiviate left the screen plays again when it comes back. */
    @Test
    fun theChannelPlaysAgainWhenTiviateComesBack() {
        play("/list.m3u", "Fixture")
        val channel = graph.player.current.value
        assertNotNull(channel)
        scenario!!.moveToState(Lifecycle.State.CREATED) // Home: onStop frees the connection
        rule.waitUntil(5_000) { graph.player.current.value == null }
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(15_000) { graph.player.current.value?.id == channel!!.id && graph.player.engine.state.value.isPlaying }
        assertTrue(graph.player.engine.state.value.isPlaying)
    }
}

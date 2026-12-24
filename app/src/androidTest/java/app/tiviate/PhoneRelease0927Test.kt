package app.tiviate

import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.27 on a phone (-e phone true): subtitle sync (#207) opened by touch in the fullscreen player, with a screenshot to look at. */
@RunWith(AndroidJUnit4::class)
class PhoneRelease0927Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    @Test
    fun subtitleSyncByTouchIsSavedForTheChannelOnClose() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        val key = graph.player.current.value!!.let { "${it.playlistId}:${it.stableKey}" }
        rule.onRoot().performTouchInput { click(center) }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.onNode(hasScrollToKeyAction() and hasAnyAncestor(hasTestTag("options_panel"))).performScrollToKey("option_subtitle_sync")
        rule.onNodeWithTag("option_subtitle_sync").performClick()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("subtitle_sync_dialog_plus") }
        repeat(3) { rule.onNodeWithTag("subtitle_sync_dialog_plus").performClick(); rule.waitForIdle() }
        rule.waitUntil(3_000) { graph.player.engine.subtitleOffsetMs == 300 }
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/subtitle_sync_phone.png").close()
        Thread.sleep(800)
        assertEquals("not saved while the dialog is open", 0, runBlocking { graph.settings.settings.first() }.subtitleOffsetFor(key))
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent 4").close()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first() }.channelSubtitleOffsets[key] == 300 }
        assertEquals(300, graph.player.engine.subtitleOffsetMs)
    }
}

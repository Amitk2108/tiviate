package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.27 on the TV: subtitle sync (GitHub #207, rodvieirasilva) with the fixes made on merging it. */
@RunWith(AndroidJUnit4::class)
class Release0927Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var key = ""

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun settingsNow() = runBlocking { graph.settings.settings.first() }

    private fun play(list: String = "/list.m3u", configure: (app.tiviate.data.AppSettings) -> app.tiviate.data.AppSettings = { it }) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url(list), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { configure(it.copy(activePlaylistId = id, startFullscreen = true)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        key = graph.player.current.value!!.let { "${it.playlistId}:${it.stableKey}" }
    }

    private fun openSubtitleSync() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(40) { i ->
            if (runCatching { rule.onNodeWithTag("option_subtitle_sync").assertIsFocused() }.isSuccess) {
                Remote.ok()
                rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("subtitle_sync_dialog_plus") }
                rule.waitForIdle()
                return
            }
            if (i == 0) Remote.left(4) else Remote.right()
            rule.waitForIdle()
        }
        throw AssertionError("could not reach the Subtitle sync card")
    }

    /** Each step moves the subtitles at once; the value is saved once, when the dialog closes (not at every step). */
    @Test
    fun subtitleSyncMovesTheSubtitlesAndSavesOnClose() {
        play()
        openSubtitleSync()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("subtitle_sync_dialog_plus").assertIsFocused() }.isSuccess }
        repeat(3) { Remote.ok(); rule.waitForIdle() }
        rule.waitUntil(3_000) { graph.player.engine.subtitleOffsetMs == 300 }
        assertEquals("not saved while the dialog is open", 0, settingsNow().subtitleOffsetFor(key))
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/subtitle_sync_tv.png").close()
        Thread.sleep(800)
        // A settings change meanwhile (any, from anywhere) doesn't put the old value back.
        runBlocking { graph.settings.update { it.copy(bannerTimeoutMs = it.bannerTimeoutMs + 1) } }
        rule.waitForIdle()
        assertEquals(300, graph.player.engine.subtitleOffsetMs)
        Remote.back()
        rule.waitUntil(5_000) { settingsNow().subtitleOffsetFor(key) == 300 }
        assertEquals("this channel's own value", 300, settingsNow().channelSubtitleOffsets[key])
        assertEquals(300, graph.player.engine.subtitleOffsetMs)
    }

    /** Up to a minute either way, whatever asks for more (the dialog, the assistant, a saved value). */
    @Test
    fun theDelayStopsAtAMinute() {
        play { it.copy(subtitleOffsetMs = 999_000) }
        rule.waitUntil(3_000) { graph.player.engine.subtitleOffsetMs == 60_000 }
        rule.runOnIdle { graph.player.trySubtitleOffset(-500_000) }
        rule.waitUntil(3_000) { graph.player.engine.subtitleOffsetMs == -60_000 }
        rule.runOnIdle { graph.player.trySubtitleOffset(null) }
        rule.waitUntil(3_000) { graph.player.engine.subtitleOffsetMs == 60_000 }
    }

    /** The merge's blocker: with a delay the player no longer keeps played video and sound, so it keeps playing. */
    @Test
    fun aLongDelayKeepsThePictureGoing() {
        // A live stream (the other test channel is a 12 s film that simply ends).
        play("/ignores.m3u") { it.copy(subtitleOffsetMs = 60_000) }
        Thread.sleep(20_000)
        val state = graph.player.engine.state.value
        assertTrue("still playing, no error (${state.error})", state.isPlaying && state.error == null)
        var buffered = 0L
        rule.runOnIdle { buffered = graph.player.engine.stats().bufferedMs }
        assertTrue("still loading ahead ($buffered ms)", buffered > 0)
    }
}

package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.assertIsFocused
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** PR #239 (universam1): live TV moved back in shows the programme on screen, and can start it again without an archive. */
@RunWith(AndroidJUnit4::class)
class RewindGuideTest {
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

    private fun <T> onMain(block: () -> T): T {
        var out: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { out = block() }
        @Suppress("UNCHECKED_CAST") return out as T
    }

    private fun launch() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Window", fixtures.url("/window.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val first = graph.db.channels().allInPlaylist(id).minBy { it.sortIndex }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, lastChannelKey = first.stableKey, epgPastDays = 1) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { engine.state.value.isPlaying && onMain { engine.seekInfo() }?.live == true }
    }

    /** Minutes the picture is behind the end of the window. */
    private fun behind() = onMain { engine.seekInfo()!!.let { (it.durationMs - it.positionMs) / 60_000.0 } }

    private fun shot(name: String) {
        rule.waitForIdle()
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).executeShellCommand("screencap -p /sdcard/r239-$name.png")
    }

    @Test
    fun rewoundItNamesTheProgrammeOnScreenAndStartsItAgain() {
        launch()
        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(10_000) { rule.textExists("W1 show 5") }
        shot("live")
        Remote.back()
        onMain { engine.seekBy(-12 * 60_000L) } // the show on air began 5 minutes ago: 7 minutes into the one before's last ten
        rule.waitUntil(10_000) { engine.state.value.isPlaying && behind() > 11 }
        Remote.ok()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("options_panel") && rule.textExists("W1 show 4") }
        shot("rewound")
        var tries = 0
        while (tries++ < 14 && runCatching { rule.onNode(hasTestTag("option_start_over")).assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() }
        Remote.ok()
        rule.waitUntil(10_000) { behind() > 14 && engine.state.value.isPlaying }
        assertEquals("its start, 15 minutes ago", 15.0, behind(), 0.7)
    }

    /** OK on a programme that aired, on another channel: its preview starts at the programme's start, and the guide stays open. */
    @Test
    fun aProgrammeThatAiredPlaysFromTheRewindWindow() {
        launch()
        Remote.right()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(10_000) { rule.textExists("W2 show 5") }
        Remote.down()
        rule.waitForIdle()
        Thread.sleep(1_500)
        Remote.hold(KeyEvent.KEYCODE_DPAD_LEFT, 560)
        rule.waitForIdle()
        shot("guide-past")
        Remote.ok()
        rule.waitUntil(20_000) { graph.player.current.value?.name == "Window 2" && engine.state.value.isPlaying && onMain { engine.seekInfo() }?.rewound == true }
        assertTrue("from a programme's start: ${behind()} min behind", behind() > 9)
        assertTrue("the guide stays", rule.onAllNodesWithTagExists("guide_screen"))
        shot("guide-after")
    }
}

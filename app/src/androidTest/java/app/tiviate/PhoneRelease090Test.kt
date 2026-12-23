package app.tiviate

import android.app.UiAutomation
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tiviate 0.9.0 on a phone (-e phone true): GitHub #86, #87 and #89. */
@RunWith(AndroidJUnit4::class)
class PhoneRelease090Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    /** The phone's Live screen with the fixture playlist, nothing playing until a channel is tapped (the default). */
    private fun launch() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_channel_0") }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(600)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone/$name.png").close()
        Thread.sleep(600)
    }

    /** GitHub #86: a channel tapped, the app left while it loads, and back: it plays again, not "Tap a channel". */
    @Test
    fun theChannelLeftWhileLoadingPlaysOnReturn() {
        launch()
        rule.onNodeWithTag("phone_channel_0").performClick()
        rule.waitUntil(5_000) { graph.player.current.value != null }
        val channel = graph.player.current.value!!
        scenario!!.moveToState(Lifecycle.State.CREATED)
        rule.waitUntil(5_000) { graph.player.current.value == null }
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(15_000) { graph.player.current.value?.id == channel.id && graph.player.engine.state.value.isPlaying }
    }

    /** GitHub #87: the Reload button over the video starts a stuck channel again. */
    @Test
    fun reloadOverTheVideoStartsTheChannelAgain() {
        launch()
        rule.onNodeWithTag("phone_channel_0").performClick()
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        val channel = graph.player.current.value
        val starts = graph.player.engine.startCount
        rule.onNodeWithTag("phone_video").performClick()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithContentDescription("Reload").assertExists() }.isSuccess }
        shot("30-reload")
        rule.onNodeWithContentDescription("Reload").performClick()
        rule.waitUntil(15_000) { graph.player.engine.startCount > starts && graph.player.engine.state.value.isPlaying }
        assertEquals(channel?.id, graph.player.current.value?.id)
    }

    /** GitHub #89: the phone guide (a screenshot to look at: start times under the titles, no lone "…"). */
    @Test
    fun thePhoneGuideShowsStartTimes() {
        launch()
        rule.onNodeWithTag("tab_guide").performClick() // GitHub #190: the bottom bar's TV guide (the chip was the same)
        rule.waitUntil(10_000) { rule.textExists("Aurora News Show 3") }
        shot("31-guide-times")
    }
}

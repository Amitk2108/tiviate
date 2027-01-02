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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 1.6.5: the channel list beside a channel with and without guide programmes. */
@RunWith(AndroidJUnit4::class)
class Release165Test {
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

    private fun openList(list: String) {
        val channel = runBlocking {
            val id = graph.playlists.addM3uUrl("Live", fixtures.url(list), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val first = graph.db.channels().allInPlaylist(id).first()
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, lastChannelKey = first.stableKey) }
            id
        }
        rule.waitUntil(20_000) { runBlocking { graph.db.channels().allInPlaylist(channel).first().epgRef != null } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).executeShellCommand("screencap -p /sdcard/r165-$name.png")
    }

    @Test
    fun aGuideWithoutProgrammesLeavesItsColumnOut() {
        openList("/namesonly.m3u")
        assertNotNull(graph.player.current.value?.epgRef)
        Thread.sleep(1_500) // the column asks the guide after 250 ms
        rule.waitForIdle()
        assertTrue("no empty column", !rule.onAllNodesWithTagExists("channel_programmes"))
        shot("without")
    }

    @Test
    fun aGuideWithProgrammesKeepsItsColumn() {
        openList("/livetsguide.m3u")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_programme_now") }
        Thread.sleep(1_000)
        assertTrue(rule.onAllNodesWithTagExists("channel_programmes"))
        shot("with")
    }
}

package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import app.tiviate.ui.FormFactor
import app.tiviate.ui.forcedFormFactor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The phone's channel list under the video (PR #62): it opens on the playing channel, once, and then stays where the viewer put it. */
@RunWith(AndroidJUnit4::class)
class PhoneListTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        forcedFormFactor = FormFactor.PHONE
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
        forcedFormFactor = FormFactor.TV
    }

    @Test
    fun switchingChannelsDoesNotPullTheListBackToThePlayingChannel() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Big", fixtures.url("/big.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = false) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_channel_0") }
        rule.onNodeWithTag("phone_channel_0").performClick()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Big 1" }
        rule.waitForIdle()
        // The viewer scrolls far down the list, then the channel changes (here as a swipe on the video would).
        rule.onNodeWithTag("phone_channel_list").performScrollToIndex(40)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("phone_channel_40") }
        val second = runBlocking { graph.channels.list(graph.player.current.value!!.playlistId, app.tiviate.data.Category.All)[1] }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.player.tune(second, null) }
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Big 2" }
        Thread.sleep(1_000)
        rule.waitForIdle()
        assertTrue("the list stays where the viewer scrolled", rule.onAllNodesWithTagExists("phone_channel_40"))
    }
}

package app.tiviate

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The channel list opened deep inside a long category still has the playing channel focused. */
@RunWith(AndroidJUnit4::class)
class DeepListTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Big", fixtures.url("/big.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val deep = graph.channels.byNumber(id, 350)!!
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, lastChannelKey = deep.stableKey) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Big 350" && graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    /** The list's focus is on [name]: the player's own banner shows the playing channel's name before the list has the focus. */
    private fun focusedOn(name: String) = rule.waitUntil(5_000) {
        rule.onAllNodes(androidx.compose.ui.test.isFocused() and androidx.compose.ui.test.hasText(name, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    @Test
    fun listOpensOnThePlayingChannelDeepInTheCategory() {
        Remote.ok() // options; "Channels" is the first tile
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") }
        focusedOn("Big 350")
        Remote.down()
        Remote.ok() // tunes the focused row: only right if focus started on Big 350
        runCatching { rule.waitUntil(8_000) { graph.player.current.value?.name == "Big 351" } }
        org.junit.Assert.assertEquals("Down then OK from the playing row", "Big 351", graph.player.current.value?.name)
    }

    @Test
    fun pageDownJumpsAScreenOfChannels() {
        Remote.ok() // options; "Channels" is the first tile
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") }
        focusedOn("Big 350")
        Remote.press(android.view.KeyEvent.KEYCODE_PAGE_DOWN)
        Remote.ok()
        rule.waitUntil(8_000) { (graph.player.current.value?.number ?: 0) >= 353 }
    }

}

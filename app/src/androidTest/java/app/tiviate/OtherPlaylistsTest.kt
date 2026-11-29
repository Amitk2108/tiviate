package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The same five channels in an M3U playlist and an Xtream account: a channel that can't play comes from the
 * other playlist, and multi-view keeps each account within its connections (the fixture allows 2).
 */
@RunWith(AndroidJUnit4::class)
class OtherPlaylistsTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var m3u = 0L
    private var xtream = 0L

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            m3u = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(m3u).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            xtream = graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            graph.playlists.sync(xtream).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    /** Fullscreen on [active]'s channels, once the first one plays. */
    private fun launch(active: Long) {
        runBlocking { graph.settings.update { it.copy(activePlaylistId = active, startFullscreen = true) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    /** [name] is the viewer's channel and plays from the Xtream account's copy of it. */
    private fun playsFromXtream(name: String): Boolean {
        val from = graph.player.playingFrom.value ?: return false
        val state = graph.player.engine.state.value
        return graph.player.current.value?.name == name && from.channel.name == name && from.playlist.name == "Fixture Xtream" &&
            state.isPlaying && state.channelKey == "${from.channel.playlistId}:${from.channel.stableKey}"
    }

    @Test
    fun aFailingChannelPlaysFromTheOtherPlaylistAndZappingStaysInTheList() {
        launch(m3u)
        fixtures.failStreams = true
        Remote.up() // the next channel: its link now fails
        rule.waitUntil(30_000) { playsFromXtream("Beacon Sports") }
        assertEquals("the viewer's own channel stays the channel", m3u, graph.player.current.value?.playlistId)
        assertEquals(m3u, runBlocking { graph.settings.settings.first() }.activePlaylistId)
        assertFalse(rule.onAllNodesWithTagExists("error_card"))
        rule.waitUntil(5_000) { // the toast
            rule.onAllNodes(hasText("Playing from Fixture Xtream") and !hasAnyAncestor(hasTestTag("zap_banner")), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(3_000) {
            rule.onAllNodes(hasTestTag("zap_banner") and hasAnyDescendant(hasText("Playing from Fixture Xtream")), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        Remote.up() // zapping goes on through the viewer's list; this channel's link fails too
        rule.waitUntil(30_000) { playsFromXtream("Cobalt Movies") }
        assertEquals(m3u, graph.player.current.value?.playlistId)

        // Back to the first one: straight to its copy, faster than the dead link's ~5 s of tries.
        Remote.press(KeyEvent.KEYCODE_CHANNEL_DOWN)
        rule.waitUntil(3_000) { playsFromXtream("Beacon Sports") }
        assertTrue(graph.player.engine.currentUrl.orEmpty().contains("/live/u/p/"))
    }

    @Test
    fun whenEveryCopyFailsTheErrorCardSaysWhatWasTriedAndTryAgainStartsOver() {
        launch(m3u)
        fixtures.failStreams = true
        fixtures.failLive = true
        Remote.up()
        rule.waitUntil(40_000) { rule.onAllNodesWithTagExists("error_card") }
        assertEquals("Beacon Sports", graph.player.current.value?.name)
        assertEquals(m3u, graph.player.current.value?.playlistId)
        assertNull(graph.player.playingFrom.value)
        assertTrue(rule.textOf("error_detail"), rule.textOf("error_detail").contains("Fixture Xtream"))

        fixtures.failStreams = false
        fixtures.failLive = false
        rule.onNodeWithTag("error_retry").activate()
        rule.waitUntil(15_000) {
            graph.player.engine.state.value.isPlaying && graph.player.engine.currentUrl.orEmpty().contains("/hls/") && graph.player.playingFrom.value == null
        }
    }

    private fun tilePlaying(i: Int) = rule.onAllNodes(
        hasTestTag("multiview_tile_$i") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "playing"),
    ).fetchSemanticsNodes().isNotEmpty()

    /** OK on the selected tile, then [name] from its channel list. */
    private fun pick(name: String) {
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists(name) }
        rule.onNodeWithTag("choice_$name", useUnmergedTree = true).activate()
    }

    @Test
    fun aFullAccountTakesTheTileFromAnotherPlaylistOrSaysSo() {
        launch(xtream)
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) }

        Remote.right()
        pick("Beacon Sports")
        rule.waitUntil(15_000) { tilePlaying(1) }

        // Both of the account's connections are in use: the third tile plays from the M3U playlist.
        Remote.down()
        Remote.left()
        pick("Cobalt Movies")
        rule.waitUntil(15_000) { tilePlaying(2) && rule.textExists("Cobalt Movies · Playing from Fixture") }

        runBlocking { graph.settings.update { it.copy(failoverToOtherPlaylists = false) } }
        Remote.right()
        pick("Delta Kids")
        rule.waitUntil(5_000) { rule.textExists("Delta Kids · Connections: 2/2") }
        assertFalse("no stream is opened past the limit", tilePlaying(3))
    }

    /** Review: two picks made while the account's limit was still being asked each counted only the tiles before them. */
    @Test
    fun picksMadeWhileTheLimitIsAskedStillCountEachOther() {
        runBlocking { graph.settings.update { it.copy(failoverToOtherPlaylists = false) } }
        launch(xtream)
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) }

        fixtures.slowAccount = true
        Remote.right()
        pick("Beacon Sports") // waits 3 s for the account's limit
        Remote.down()
        pick("Cobalt Movies") // picked meanwhile: the account is full once Beacon Sports counts
        rule.waitUntil(15_000) { tilePlaying(1) && rule.textExists("Cobalt Movies · Connections: 2/2") }
        assertFalse("no third stream on a 2-connection account", tilePlaying(3))
    }
}

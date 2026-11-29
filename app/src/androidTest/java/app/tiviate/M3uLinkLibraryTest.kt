package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.PlaylistType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An Xtream panel's M3U link (…/get.php?username=…&password=…): live TV from the M3U, Movies & Series from the panel. */
@RunWith(AndroidJUnit4::class)
class M3uLinkLibraryTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var playlistId = 0L

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            graph.playlists.playlists.first().forEach { graph.playlists.delete(it.id) }
            playlistId = graph.playlists.addM3uUrl("Panel link", fixtures.url("/get.php?username=u&password=p&type=m3u_plus&output=ts"), null, null)
            graph.playlists.sync(playlistId).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = playlistId, startFullscreen = true) }
        }
        // Movies & Series load after the channels, in the background.
        rule.waitUntil(15_000) { runBlocking { graph.library.count(playlistId).first() } == FixtureServer.LIBRARY_COUNT }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    @Test
    fun theLinkStaysM3uAndHasMoviesAndSeries() {
        assertEquals(PlaylistType.M3U_URL, runBlocking { graph.playlists.get(playlistId) }?.type)
        assertTrue("live TV plays the M3U's channel", graph.player.engine.currentUrl.orEmpty().contains("/hls/master.m3u8"))

        // Fullscreen → guide → its menu → Movies & Series.
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_library") }
        rule.waitForIdle()
        rule.downToRail("rail_library") // past Sports when the playlist has a guide
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") && rule.onAllNodesWithTagExists("library_rows") }

        // Rows can arrive a moment later: try until the films' row is there.
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("library_rows").performScrollToKey("c:Films") }.isSuccess }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_row_Films_item_0") }
    }
}

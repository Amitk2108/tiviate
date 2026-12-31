package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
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

/** 1.6.4: what the reports after 1.6.3 asked for. */
@RunWith(AndroidJUnit4::class)
class Release164Test {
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

    /** Opens the app on [list]'s first channel; gives the playlist's id. */
    private fun live(list: String): Long = runBlocking {
        val id = graph.playlists.addM3uUrl("Live", fixtures.url(list), null, null)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        val first = graph.db.channels().allInPlaylist(id).minBy { it.sortIndex }
        graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, lastChannelKey = first.stableKey) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { engine.state.value.isPlaying }
        id
    }

    private fun openGuide() {
        Remote.right()
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).executeShellCommand("screencap -p /sdcard/r164-$name.png")
    }

    /** Reddit (Djjubee): in the guide Up on the first channel stopped at the tabs; Up once more goes round to the last channel. */
    @Test
    fun upTwiceInTheGuideReachesTheLastChannel() {
        val id = live("/big.m3u")
        val last = runBlocking { graph.db.channels().allInPlaylist(id) }.maxBy { it.sortIndex }
        openGuide()
        Remote.up()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_tabs_focused") }
        Remote.up()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_tabs_focused") && rule.textExists(last.name) }
        shot("guide-last")
        Remote.ok() // previews the focused channel
        rule.waitUntil(10_000) { graph.player.current.value?.name == last.name }
    }

    /** Reddit (pruebasa, Expensive-Elk3791): the films and series in an M3U list were on Live TV only. */
    @Test
    fun anM3uListsFilmsAndSeriesPlayFromMoviesAndSeries() {
        val id = live("/m3ufilms.m3u")
        assertEquals(listOf("News"), runBlocking { graph.db.channels().allInPlaylist(id) }.map { it.name })
        openGuide()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_library") }
        rule.waitForIdle()
        rule.downToRail("rail_library")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_rows") }
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("library_rows").performScrollToKey("c:Films") }.isSuccess }
        shot("films")
        rule.onNodeWithTag("library_row_Films_item_0").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("movie_play") }
        shot("film")
        rule.onNodeWithTag("movie_play").activate()
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("vod_player") && engine.state.value.isPlaying }
        assertTrue(engine.currentUrl, engine.currentUrl.orEmpty().contains("/movie/u/p/501.m3u8"))
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("vod_player") }
        Remote.back()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_tab_series") }
        rule.onNodeWithTag("library_tab_series").activate()
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("library_rows").performScrollToKey("c:Shows") }.isSuccess }
        rule.onNodeWithTag("library_row_Shows_item_0").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("series_episode_1") }
        shot("series")
        rule.onNodeWithTag("series_episode_1").activate()
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("vod_player") && engine.state.value.isPlaying }
        assertTrue(engine.currentUrl, engine.currentUrl.orEmpty().contains("/series/u/p/702.m3u8"))
    }
}

package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.ChannelEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tiviate 0.8.6 on a TV remote: the playlist in the side menu (#70), Radar (#77) and Sports' event channels. */
@RunWith(AndroidJUnit4::class)
class Release086Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var playlistId = 0L

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun start(configure: (AppSettings) -> AppSettings = { it }, before: suspend () -> Unit = {}) {
        runBlocking {
            playlistId = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(playlistId).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { configure(it.copy(activePlaylistId = playlistId, startFullscreen = true)) }
            before()
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isSuccess

    private fun shows(tag: String, text: String) =
        rule.onAllNodes(hasTestTag(tag) and (hasText(text, substring = true) or hasAnyDescendant(hasText(text, substring = true))), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()

    /** Fullscreen → the guide → its groups → the side menu. */
    private fun openSideMenu() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") && focused("rail_tv") }
    }

    /** GitHub #70: the side menu names the playlist; OK lists them all and switches to the one picked. */
    @Test
    fun thePlaylistInTheSideMenuSwitchesPlaylists() {
        var second = 0L
        start(before = {
            second = graph.playlists.addM3uUrl("Second list", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(second).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        })
        openSideMenu()
        org.junit.Assert.assertTrue(shows("rail_playlists", "Fixture"))
        Remote.up() // Ask Tiviate
        Remote.up() // Search
        Remote.up() // the playlist
        rule.waitUntil(3_000) { focused("rail_playlists") }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("playlist_picker") && focused("choice_Fixture") }
        Remote.down()
        rule.waitUntil(3_000) { focused("choice_Second list") }
        Remote.ok()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().activePlaylistId } == second }
        // The guide shows the other playlist (on a TV nothing starts by itself there: OK plays a channel).
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("playlist_picker") }
        Remote.left()
        rule.waitUntil(5_000) { shows("guide_groups", "Second list") }
    }

    /** One playlist: no playlist entry, and Up from Search stays put. */
    @Test
    fun withOnePlaylistTheSideMenuHasNoPlaylistEntry() {
        start()
        openSideMenu()
        org.junit.Assert.assertTrue(!rule.onAllNodesWithTagExists("rail_playlists"))
        Remote.up()
        Remote.up()
        rule.waitUntil(3_000) { focused("rail_search") }
    }

    /** GitHub #77: Radar lists what just started and what starts soon; a kind narrows them, OK plays one on now. */
    @Test
    fun radarListsWhatJustStartedAndWhatStartsSoon() {
        start()
        openSideMenu()
        rule.downToRail("rail_radar")
        Remote.ok()
        // It opens on the newest show that started, just above the Now line.
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("radar_screen") && rule.onAllNodesWithTagExists("radar_soon_0") && focused("radar_started_0") }
        Remote.left()
        // Up only until "All": past it, Up goes on into the timeline above.
        repeat(7) { if (!focused("radar_kind_0")) { Remote.up(); rule.waitForIdle() } }
        rule.waitUntil(3_000) { focused("radar_kind_0") }
        Remote.down() // Sports: only Beacon Sports' shows are sport in the fixture guide
        rule.waitUntil(3_000) { focused("radar_kind_1") }
        Remote.ok()
        rule.waitUntil(10_000) { shows("radar_started_0", "Beacon Sports") && !rule.onAllNodesWithTagExists("radar_started_1") }
        Remote.right()
        rule.waitUntil(3_000) { focused("radar_started_0") }
        Remote.ok()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Beacon Sports" }
    }

    /** Reddit (flchamp89): the provider's event channels show in Sports; "Live events only" leaves out what starts later. */
    @Test
    fun eventChannelsShowInSportsAndLiveOnlyLeavesOutLater() {
        start(configure = { it.copy(showSports = true, sports = it.sports.copy(sportsScores = false, sportsLiveOnly = false)) }, before = {
            graph.db.channels().insertAll(
                listOf(
                    ChannelEntity(
                        playlistId = playlistId, stableKey = "event-1", number = 90, name = "NBA 01 | Lakers vs Celtics 19:30", groupName = "Live Events",
                        logoUrl = null, streamUrl = fixtures.url("/hls/master.m3u8") + "?event=1", tvgId = null, tvgName = null, userAgent = null,
                        referrer = null, epgRef = "event-1", logoFallback = null, catchupDays = null, sortIndex = 90, syncStamp = 1,
                    ),
                ),
            )
        })
        openSideMenu()
        rule.downToRail("rail_sports")
        Remote.ok()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_screen") && shows("sports_event_0", "Lakers vs Celtics") }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_later_0") }
        rule.onNodeWithTag("sports_live_only").activate()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("sports_later_0") && rule.onAllNodesWithTagExists("sports_now_0") }
        assertEquals(true, runBlocking { graph.settings.settings.first().sports.sportsLiveOnly })
        rule.onNodeWithTag("sports_event_0").activate()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "NBA 01 | Lakers vs Celtics 19:30" }
    }
}

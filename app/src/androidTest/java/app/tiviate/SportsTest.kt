package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SportsEndpoints
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sports on now from the viewer's own guide (the fixture lists Beacon Sports' shows as "Sports"), and with scores on
 * the fixture's ESPN: Arsenal v Chelsea live, which Beacon Sports' guide names.
 */
@RunWith(AndroidJUnit4::class)
class SportsTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val espn = SportsEndpoints.espn
    private val cricket = SportsEndpoints.cricket

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        // Never the real ESPN, even by mistake: every test here counts what the fixture is asked.
        SportsEndpoints.espn = fixtures.url("/espn")
        SportsEndpoints.cricket = fixtures.url("/espn/cricket/scorepanel")
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        SportsEndpoints.espn = espn
        SportsEndpoints.cricket = cricket
        scenario.close()
        fixtures.shutdown()
    }

    /** Fullscreen → the guide → its side menu → Sports. */
    private fun openSports() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_sports") }
        rule.waitForIdle()
        Remote.down() // TV → Sports
        rule.waitForIdle()
        rule.onNodeWithTag("rail_sports").assertIsFocused()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_screen") }
    }

    /**
     * A user: Sports and Radar "always load" when opened. Loaded in the background (the side menu opening starts it, and a
     * while after start), the games are there as Sports opens: no wait for the guide to be read.
     */
    @Test
    fun sportsShowsItsGamesAtOnceAfterTheBackgroundLoad() {
        val pid = runBlocking { graph.settings.settings.first().activePlaylistId!! }
        runBlocking { graph.channels.warmSportsAndRadar(pid, sports = true, radar = true) }
        assertTrue("loaded", graph.channels.sportsPeek(pid) != null && graph.channels.radarPeek(pid) != null)
        openSports()
        // On the first frames, not after a load: a short wait only for the screen to be laid out.
        rule.waitUntil(1_500) { rule.onAllNodesWithTagExists("sports_now_0") && rule.textExists("Beacon Sports Show") }
    }

    @Test
    fun theSideMenuOpensSportsWhereOkPlaysTheGameOnNow() {
        openSports()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_now_0") && rule.textExists("Beacon Sports Show") }
        assertTrue("the video keeps playing beside it", rule.onAllNodesWithTagExists("search_video"))
        rule.waitForIdle()
        rule.onNodeWithTag("sports_now_0").assertIsFocused()
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.current.value?.name == "Beacon Sports" }
        assertTrue("Sports stays open", rule.onAllNodesWithTagExists("sports_screen"))
        Remote.back()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") && !rule.onAllNodesWithTagExists("sports_screen") }
    }

    /** A viewer kept asking for a way to turn Sports off: off, the side menu and the empty Search leave it out. */
    @Test
    fun withSportsOffTheSideMenuAndTheEmptySearchLeaveItOut() {
        runBlocking { graph.settings.update { it.copy(showSports = false) } }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_search") }
        rule.waitForIdle()
        assertFalse("no Sports in the side menu", rule.onAllNodesWithTagExists("rail_sports"))
        rule.onNodeWithTag("rail_search").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_screen") }
        Thread.sleep(3_000) // the guide's games load at once when shown
        rule.waitForIdle()
        assertFalse("no games in the empty Search", rule.onAllNodesWithTagExists("sports_now_0"))
    }

    /**
     * Owner, on his TV: in Sports (opened from the guide) a second OK on the playing game goes fullscreen (it went back
     * to the guide), and the preview names its channel and goes fullscreen on OK too.
     */
    @Test
    fun aSecondOkOnThePlayingGameGoesFullscreen() {
        openSports()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_now_0") && rule.textExists("Beacon Sports Show") }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.current.value?.name == "Beacon Sports" }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_video_channel") }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("sports_screen") && !rule.onAllNodesWithTagExists("guide_screen") && rule.onAllNodesWithTagExists("player_screen") }
    }

    @Test
    fun withScoresOffTheScoresServiceIsNeverAsked() {
        openSports()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_now_0") && rule.onAllNodesWithTagExists("sports_scores_hint") }
        rule.waitForIdle()
        rule.onNodeWithTag("sports_now_0").assertIsFocused()
        // The board would ask a moment after the rows appear (off the main thread): give it the time to.
        repeat(6) {
            Thread.sleep(500)
            assertEquals("ESPN is never asked", 0, fixtures.espnRequests.get())
        }
    }

    @Test
    fun withScoresTheLiveGameShowsItsChannelsAndOkPlaysIt() {
        runBlocking { graph.settings.update { it.copy(sports = it.sports.copy(sportsScores = true, sportsLeagues = setOf("soccer/eng.1"))) } }
        openSports()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_game_9001") && rule.textExists("Showing it") } // the card: logo, name, ✓ Showing it
        rule.waitForIdle()
        rule.onNodeWithTag("sports_game_9001").assertIsFocused()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_channels") && rule.textExists("MAYBE · Aurora News") }
        rule.onNodeWithTag("choice_SHOWING IT · Beacon Sports").activate()
        rule.waitUntil(5_000) { graph.player.current.value?.name == "Beacon Sports" }
        assertTrue("Sports stays open", rule.onAllNodesWithTagExists("sports_screen"))
        // Hold OK on the game: following its home side adds it to My teams.
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("sports_channels") }
        rule.waitForIdle()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("sports_game_9001").assertIsFocused() }.isSuccess } // back on the card
        Remote.longOk()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_game_menu") }
        rule.waitForIdle()
        rule.onNodeWithTag("choice_Follow Arsenal").assertIsFocused()
        Remote.ok()
        // "My teams" joins the leagues on the left; it lists the followed side's game.
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_league_mine") }
        rule.onNodeWithTag("sports_league_mine").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_mine_9001") }
        assertTrue(runBlocking { graph.settings.settings.first().sports.sportsTeams }.any { it.startsWith("soccer/eng.1\u001F359\u001F") })
    }

    /** 0.7.4 (Tevium idea): spoiler-free scores stay hidden until asked; hold OK → Show score. */
    @Test
    fun hiddenScoresShowOnlyWhenAsked() {
        runBlocking { graph.settings.update { it.copy(sports = it.sports.copy(sportsScores = true, sportsLeagues = setOf("soccer/eng.1"), sportsHideScores = app.tiviate.data.ScoreSpoilers.ALL)) } }
        openSports()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_game_9001") && rule.textExists("Showing it") } // the card: logo, name, ✓ Showing it
        rule.waitForIdle()
        // The card: the league, then a "Live" pill (not the clock, nor the score).
        val card = androidx.compose.ui.test.hasTestTag("sports_game_9001")
        fun onCard(text: String) = rule.onAllNodes(card and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText(text)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        assertTrue("live, but not the clock or the score", onCard("Premier League") && onCard("Live") && !rule.textExists("12'"))
        rule.onNodeWithTag("sports_game_9001").assertIsFocused()
        Remote.longOk()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_game_menu") }
        rule.waitForIdle()
        rule.onNodeWithTag("choice_Show score").assertIsFocused()
        Remote.ok()
        rule.waitUntil(5_000) { rule.textExists("12'") }
    }

    /** 0.7.4 (imd-tv idea): hold OK → Game details shows the line-ups and the league table. */
    @Test
    fun aGamesPageShowsLineUpsAndTheTable() {
        runBlocking { graph.settings.update { it.copy(sports = it.sports.copy(sportsScores = true, sportsLeagues = setOf("soccer/eng.1"))) } }
        openSports()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_game_9001") }
        rule.waitForIdle()
        rule.onNodeWithTag("sports_game_9001").assertIsFocused()
        Remote.longOk()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_game_menu") && rule.textExists("Game details") }
        rule.onNodeWithTag("choice_Game details", useUnmergedTree = true).activate()
        rule.waitUntil(10_000) { rule.textExists("Line-ups") && rule.textExists("David Raya") && rule.textExists("1. Arsenal") }
    }
}

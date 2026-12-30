package app.tiviate

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SportsEndpoints
import app.tiviate.data.SyncProgress
import app.tiviate.data.VodPlay
import app.tiviate.ui.Navigator
import app.tiviate.ui.Screen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The new look, where it changed how a screen is walked with the remote: My teams' three parts and the film player's row of buttons. */
@RunWith(AndroidJUnit4::class)
class NewLookTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val espn = SportsEndpoints.espn
    private val standings = SportsEndpoints.standings

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        fixtures.pretty = true
        SportsEndpoints.espn = fixtures.url("/espn")
        SportsEndpoints.standings = fixtures.url("/standings")
        runBlocking {
            val id = graph.playlists.addXtream("Fixture", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, sports = it.sports.copy(sportsScores = true, sportsTeams = setOf("soccer/eng.1\u001F359\u001FArsenal"))) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { Navigator.latest?.current.let { it != null && it != Screen.Loading } }
    }

    @After
    fun tearDown() {
        scenario?.close()
        SportsEndpoints.espn = espn
        SportsEndpoints.standings = standings
        fixtures.shutdown()
    }

    private fun open(screen: Screen) = InstrumentationRegistry.getInstrumentation().runOnMainSync { Navigator.latest!!.push(screen) }

    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isSuccess

    /** Down from Add a team is the team, Right its next games, OK there its whole season; the table beside them is not in the way. */
    @Test
    fun theRemoteWalksThroughAFollowedTeamsParts() {
        open(Screen.MyTeams)
        rule.waitUntil(15_000) { rule.textExists("vs Evermoor FC") && rule.textExists("Lakeside United") }
        rule.waitUntil(3_000) { focused("my_teams_add") }
        // From Add a team (top right) Down goes to the part below it; Left from there leads to the team.
        Remote.down()
        rule.waitForIdle()
        if (!focused("my_team_359")) { Remote.left(); rule.waitForIdle() }
        rule.onNodeWithTag("my_team_359").assertIsFocused()
        Remote.right()
        rule.waitForIdle()
        check(!focused("my_team_359")) { "Right from the team stayed on it" }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("my_team_season") }
    }

    /** An episode has nine buttons, more than fit: Right reaches the last one and scrolls it into view. */
    @Test
    fun theFilmPlayersLastButtonIsReachedWithTheRemote() {
        val pid = runBlocking { graph.settings.settings.first().activePlaylistId!! }
        runBlocking { graph.settings.update { it.copy(filmSpeed = true) } }
        open(Screen.VodPlayer(VodPlay(pid, "episode:1", "Agent 327 · S1 E1", null, fixtures.url("/movie/u/p/512.m3u8"), seriesId = 21, seriesName = "Agent 327")))
        // The picture has the focus first; holding OK shows the buttons with the focus on Pause.
        rule.waitUntil(15_000) { rule.runOnIdle { graph.player.engine.state.value.isPlaying } }
        rule.waitUntil(8_000) { !rule.onAllNodesWithTagExists("vod_pause") }
        Remote.longOk()
        rule.waitUntil(3_000) { focused("vod_pause") }
        repeat(10) { if (!focused("vod_intro_set")) { Remote.right(); rule.waitForIdle() } }
        rule.onNodeWithTag("vod_intro_set").assertIsFocused().assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/new_vod_buttons.png").close()
        Thread.sleep(600)
    }
}

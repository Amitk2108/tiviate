package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Sports on now from the viewer's own guide: the fixture lists Beacon Sports' shows as "Sports". */
@RunWith(AndroidJUnit4::class)
class SportsTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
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
        scenario.close()
        fixtures.shutdown()
    }

    @Test
    fun theSideMenuOpensSportsWhereOkPlaysTheGameOnNow() {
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
}

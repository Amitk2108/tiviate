package app.tiviate

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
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

/** The 0.7.3 features on the TV, end to end through the screens. */
@RunWith(AndroidJUnit4::class)
class Release073Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun addM3u(path: String, name: String = "Fixture"): Long = runBlocking {
        val id = graph.playlists.addM3uUrl(name, fixtures.url(path), null, null)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        id
    }

    private fun launch(id: Long, configure: (app.tiviate.data.AppSettings) -> app.tiviate.data.AppSettings = { it }) {
        runBlocking { graph.settings.update { configure(it.copy(activePlaylistId = id, startFullscreen = true)) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    /** PR #27: with "repeats as sources" on, the Sources card lists the channel's links and plays the one picked. */
    @Test
    fun theSourcesCardListsTheChannelsLinksAndPlaysThePickedOne() {
        launch(addM3u("/repeats.m3u")) { it.copy(repeatsAsSources = true) }
        rule.waitUntil(5_000) { graph.player.current.value?.name == "News One" }
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        // The card is far along the row: move to it with the remote, as a viewer does.
        repeat(20) { if (!rule.onAllNodesWithTagExists("option_sources")) { Remote.right(); rule.waitForIdle() } }
        rule.onNodeWithTag("option_sources").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sources_dialog") && rule.textExists("Link 2") }
        rule.onNode(hasText("Link 2")).activate()
        rule.waitUntil(15_000) { graph.player.engine.currentUrl.orEmpty().endsWith("src=2") && graph.player.engine.state.value.isPlaying }
    }
}

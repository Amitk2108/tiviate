package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.Parental
import app.tiviate.data.Profiles
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Household profiles (Tevium idea, 0.7.4): who's watching at start, a kids profile's groups only, the PIN to leave it. */
@RunWith(AndroidJUnit4::class)
class ProfilesFlowTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var me = 0L

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val pid = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(pid).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = pid, startFullscreen = true, pinHash = Parental.hash("2468")) }
            me = graph.profiles.enable("Me")
            graph.profiles.add("Kid", kids = true, allowed = setOf(Profiles.groupKey(pid, "Entertainment")))
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    @Test
    fun aKidsProfileSeesItsGroupsOnlyAndLeavingItNeedsThePin() {
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("profile_picker") }
        rule.onNodeWithTag("choice_Kid · Kids", useUnmergedTree = true).activate()
        rule.waitUntil(15_000) { graph.player.current.value?.groupName == "Entertainment" && graph.player.engine.state.value.isPlaying }

        // The guide's groups: Entertainment only; Settings asks for the PIN, and Back keeps the guide.
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        assertTrue(rule.textExists("Entertainment") && !rule.textExists("News & Sports"))
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        assertTrue("no Movies & Series for kids", !rule.onAllNodesWithTagExists("rail_library"))
        rule.waitForIdle()
        rule.downToRailSettings()
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("pin_dialog") && rule.textExists("This is for grown-ups") }
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("pin_dialog") && !rule.onAllNodesWithTagExists("settings_screen") }

        // Back to "Me" from the side menu (it closed when Settings opened): the PIN first.
        rule.waitForIdle()
        repeat(2) { Remote.left(); rule.waitForIdle() }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_profile") }
        rule.onNodeWithTag("rail_profile").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("profile_picker") }
        rule.onNodeWithTag("choice_Me", useUnmergedTree = true).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("pin_dialog") }
        listOf(KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_8).forEach { Remote.press(it) }
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().activeProfileId } == me }
        rule.waitUntil(5_000) { rule.textExists("News & Sports") }
        val groups = runBlocking { graph.db.channels().categories(graph.settings.settings.first().activePlaylistId!!).first() }.map { it.name }
        assertEquals("the kids' limit is lifted", listOf("News & Sports", "Entertainment"), groups)
    }
}

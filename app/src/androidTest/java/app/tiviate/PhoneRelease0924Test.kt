package app.tiviate

import android.app.UiAutomation
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.24 on a phone held upright (-e phone true): GitHub #201's Manage groups buttons and the playlist chip on Movies & Series. */
@RunWith(AndroidJUnit4::class)
class PhoneRelease0924Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    private fun addM3u(path: String, name: String): Long = runBlocking {
        val id = graph.playlists.addM3uUrl(name, fixtures.url(path), null, null)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        id
    }

    private fun addXtream(name: String): Long = runBlocking {
        val id = graph.playlists.addXtream(name, XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        while (graph.library.count(id).first() < 2) kotlinx.coroutines.delay(200)
        id
    }

    private fun launch(active: Long) {
        runBlocking { graph.settings.update { it.copy(activePlaylistId = active, tmdbKey = null) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_home") }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(500)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone/$name.png").close()
    }

    /** GitHub #201 (djjuniord-boop): upright, Hide all and Show all ran past the right edge, out of reach; they wrap now. */
    @Test
    fun manageGroupsButtonsAllFitOnAPhoneHeldUpright() {
        launch(addM3u("/list.m3u", "My IPTV"))
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_groups_list") }
        rule.onNodeWithTag("phone_groups_list").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_groups_manage") }
        rule.onNodeWithTag("phone_groups_manage").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("groups_show_all") }
        Thread.sleep(800) // the screen slides in
        shot("manage_groups_upright")
        val width = rule.onRoot().fetchSemanticsNode().boundsInRoot.right
        for (tag in listOf("groups_mode", "groups_hide_all", "groups_show_all", "groups_invert")) {
            val right = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.right
            assertTrue("$tag ends at $right, past the screen's $width", right <= width)
        }
    }

    /** GitHub #201: with two playlists that have films, Movies has the playlist chip, and it switches the playlist. */
    @Test
    fun moviesHaveThePlaylistChipThatSwitchesPlaylists() {
        val first = addXtream("First Films")
        val second = addXtream("Second Films")
        launch(first)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("tab_library") }
        rule.onNodeWithTag("tab_library").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_playlist_chip") && rule.onAllNodesWithTagExists("library_manage_groups_touch") }
        shot("movies_playlist_chip")
        rule.onNodeWithTag("phone_playlist_chip").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("playlist_picker") }
        rule.onAllNodes(hasText("Second Films") and hasClickAction())[0].performClick()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().activePlaylistId } == second }
    }
}

package app.tiviate

import android.app.UiAutomation
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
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

/** Tiviate 0.8.9 on a phone (-e phone true): Series in the bottom bar, playlist sections, search and films across playlists. */
@RunWith(AndroidJUnit4::class)
class PhoneRelease089Test {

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

    private fun addXtream(): Long = runBlocking {
        val id = graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        while (graph.library.count(id).first() < 2) kotlinx.coroutines.delay(200)
        id
    }

    private fun launch(active: Long, configure: (app.tiviate.data.AppSettings) -> app.tiviate.data.AppSettings = { it }) {
        runBlocking { graph.settings.update { configure(it.copy(activePlaylistId = active, tmdbKey = null)) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_home") }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone/$name.png").close()
    }

    /** Report #159 and sofiane's email: Series beside Movies in the bottom bar, opening the Series tab. */
    @Test
    fun seriesHasItsOwnButtonInTheBottomBar() {
        launch(addXtream())
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("tab_series") }
        shot("20-bar-series")
        rule.onNodeWithTag("tab_series").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") }
        rule.waitUntil(5_000) { rule.textExists("Shows") || rule.textExists("Animation") }
        rule.onNodeWithTag("tab_library").performClick()
        rule.waitUntil(5_000) { rule.textExists("Films") }
    }

    /** sofiane: TMDB was there but hard to find; without a key the details say what it adds and open Settings → API keys. */
    @Test
    fun aFilmWithoutATmdbKeyPointsToTheApiKeys() {
        launch(addXtream())
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("tab_library") }
        rule.onNodeWithTag("tab_library").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_rows") }
        rule.onNodeWithTag("library_rows").performScrollToKey("c:Films")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_row_Films_item_0") }
        rule.onNodeWithTag("library_row_Films_item_0").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("details_tmdb_hint") }
        rule.onNodeWithTag("details_tmdb_hint").performScrollTo()
        shot("21-tmdb-hint")
        rule.onNodeWithTag("details_tmdb_hint").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") && rule.textExists("TMDB") }
    }

    /** LAUNCHdano (Reddit): the Groups sheet lists "All playlists" and each playlist as a section, the one in use open. */
    @Test
    fun theGroupsSheetShowsEachPlaylistAsASection() {
        val first = addM3u("/list.m3u", "My IPTV")
        val second = addM3u("/flussonic.m3u", "Second")
        launch(first)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_groups_list") }
        rule.onNodeWithTag("phone_groups_list").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_groups_header_all") && rule.onAllNodesWithTagExists("choice_Entertainment") }
        assertTrue(rule.onAllNodesWithTagExists("phone_groups_header_$first"))
        assertTrue(rule.onAllNodesWithTagExists("choice_Second"))
        shot("22-groups-sections")
        rule.onNodeWithTag("phone_groups_header_$first").performClick()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("choice_Entertainment") }
        rule.onNodeWithTag("choice_Second").performClick()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().activePlaylistId } == second }
    }

    /** Reddit (opolanin26): from the Groups sheet, Manage groups (to reorder them) is a tap away. */
    @Test
    fun theGroupsSheetOpensManageGroups() {
        launch(addM3u("/list.m3u", "My IPTV"))
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_groups_list") }
        rule.onNodeWithTag("phone_groups_list").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_groups_manage") }
        rule.onNodeWithTag("phone_groups_manage").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("manage_groups") && !rule.onAllNodesWithTagExists("phone_groups_dialog") }
    }

    /** Reddit (gilvicentefc, Samsung with buttons): the update prompt's Install stays above the navigation bar. */
    @Test
    fun theUpdatePromptKeepsClearOfTheNavigationBar() {
        // Three-button navigation, as on that phone (the thin gesture bar hides less).
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton").close()
        try {
            launch(addM3u("/list.m3u", "My IPTV"))
            rule.runOnUiThread { app.tiviate.ui.components.UpdatePrompt.release = app.tiviate.data.update.Release("9.9.9", "http://127.0.0.1/none.apk", 1, "Notes") }
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("update_install") }
            rule.waitForIdle()
            Thread.sleep(600) // the sheet slides up
            rule.waitForIdle()
            val bottom = rule.onNodeWithTag("update_install").fetchSemanticsNode().boundsInWindow.bottom
            var navTop = 0f
            scenario!!.onActivity { a ->
                val bar = androidx.core.view.ViewCompat.getRootWindowInsets(a.window.decorView)!!.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
                navTop = (a.window.decorView.height - bar.bottom).toFloat()
            }
            shot("24-update-prompt")
            assertTrue("Install ends at $bottom, the navigation bar starts at $navTop", bottom <= navTop)
        } finally {
            rule.runOnUiThread { app.tiviate.ui.components.UpdatePrompt.release = null }
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural").close()
        }
    }

    /** n8th8n (Reddit): search finds the other playlist's channels too, and says whose they are. */
    @Test
    fun searchFindsTheOtherPlaylistsChannels() {
        val first = addM3u("/flussonic.m3u", "Live")
        addM3u("/list.m3u", "Other list")
        launch(first)
        rule.onNodeWithTag("tab_search").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_field") }
        rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("search_field")) or (hasSetTextAction() and hasTestTag("search_field"))).performTextInput("aurora")
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("search_channel_0") && rule.onAllNodesWithTagExists("search_channel_playlist") }
        assertTrue(rule.onAllNodes(hasText("Other list") and hasTestTag("search_channel_playlist"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        shot("23-search-other-playlist")
    }

    /** n8th8n: live TV from an M3U link, films from an Xtream account beside it: Movies & Series show the account's. */
    @Test
    fun moviesComeFromTheOtherPlaylist() {
        val live = addM3u("/list.m3u", "Live")
        addXtream()
        launch(live)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("tab_library") }
        rule.onNodeWithTag("tab_library").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") && rule.textExists("Films") }
    }
}

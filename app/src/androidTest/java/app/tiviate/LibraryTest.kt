package app.tiviate

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Movies & Series of an Xtream account, with the remote: browse, play, resume, and back to live TV. */
@RunWith(AndroidJUnit4::class)
class LibraryTest {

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
            playlistId = graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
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

    private fun openLibrary() {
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
    }

    /** The home's rows come into view as they are scrolled to: scroll to the row with [key] ("c:<group>", "mylist"…). */
    private fun scrollToRow(key: String) {
        // Rows can arrive a moment later (groups load, online rows look titles up): try until the row is there.
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("library_rows").performScrollToKey(key) }.isSuccess }
        rule.waitForIdle()
    }


    /** Discussion #15 (MagedShahen-0o0): Movies & Series is one of the player's options, also with the guide screen off. */
    @Test
    fun moviesAndSeriesOpenFromThePlayersOptions() {
        runBlocking { graph.settings.update { it.copy(guideScreen = false) } }
        try {
            rule.waitForIdle()
            Remote.down()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("options_panel") && rule.onAllNodesWithTagExists("option_library") }
            rule.waitForIdle()
            // Focus starts on Play/Pause, after it.
            repeat(12) { if (runCatching { rule.onNodeWithTag("option_library").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
            rule.onNodeWithTag("option_library").assertIsFocused()
            Remote.ok()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") }
        } finally {
            runBlocking { graph.settings.update { it.copy(guideScreen = true) } }
        }
    }

    /** Reddit (WillingObscurity): a locked Movies & Series group's film asks for the PIN before its details. */
    @Test
    fun aFilmOfALockedGroupAsksForThePin() {
        runBlocking {
            graph.settings.update {
                it.copy(pinHash = app.tiviate.data.Parental.hash("2468"), lockedGroups = setOf(app.tiviate.data.Parental.libraryGroupKey(playlistId, series = false, "Films")))
            }
        }
        try {
            openLibrary()
            scrollToRow("c:Films")
            rule.onNodeWithTag("library_row_Films_item_0").activate()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("pin_dialog") }
            org.junit.Assert.assertTrue("no details before the PIN", !rule.onAllNodesWithTagExists("movie_play"))
            listOf(android.view.KeyEvent.KEYCODE_2, android.view.KeyEvent.KEYCODE_4, android.view.KeyEvent.KEYCODE_6, android.view.KeyEvent.KEYCODE_8).forEach { Remote.press(it) }
            rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("pin_dialog") && rule.onAllNodesWithTagExists("movie_play") }
        } finally {
            runBlocking { graph.settings.update { it.copy(pinHash = null, lockedGroups = emptySet()) } }
        }
    }

    @Test
    fun aFilmPlaysAndResumesThenLiveTvComesBack() {
        openLibrary()
        scrollToRow("c:Films")
        rule.onNodeWithTag("library_row_Films_item_0").activate()
        rule.waitUntil(5_000) { rule.textExists("A short test film.") } // details from the provider
        rule.onNodeWithTag("movie_play").activate()
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("vod_player") && graph.player.engine.state.value.isPlaying }
        org.junit.Assert.assertTrue(graph.player.engine.currentUrl.orEmpty(), graph.player.engine.currentUrl.orEmpty().contains("/movie/u/p/501"))
        org.junit.Assert.assertTrue("the live channel stops while a film plays", graph.player.current.value == null)
        Thread.sleep(3_000)

        Remote.back() // leaves the film: where it stopped is kept
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("movie_resume") }

        Remote.back()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("library_screen") }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("library_resume_0") } // Continue watching

        // Back to the guide it was opened from; OK plays live TV again.
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("library_screen") && rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(15_000) { graph.player.current.value != null && graph.player.engine.state.value.isPlaying && graph.player.engine.state.value.channelKey?.startsWith("vod:") == false }
    }

    /** GitHub #179: the home screen and back while a film plays: it goes on from where it was, not a black screen. */
    @Test
    fun aFilmGoesOnAfterTheHomeScreen() {
        openLibrary()
        scrollToRow("c:Films")
        rule.onNodeWithTag("library_row_Films_item_0").activate()
        rule.waitUntil(5_000) { rule.textExists("A short test film.") }
        rule.onNodeWithTag("movie_play").activate()
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("vod_player") && graph.player.engine.state.value.isPlaying }
        Thread.sleep(3_000)
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED) // Home: the app stops the player
        rule.waitUntil(5_000) { graph.player.engine.state.value.channelKey == null }
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying && graph.player.engine.currentUrl.orEmpty().contains("/movie/u/p/501") }
        org.junit.Assert.assertTrue("still the film's screen", rule.onAllNodesWithTagExists("vod_player"))
    }

    /** [tag]'s node, or one inside it, shows [text]. */
    private fun shows(tag: String, text: String): Boolean {
        val t: SemanticsMatcher = hasText(text, substring = true)
        return rule.onAllNodes(hasTestTag(tag) and (t or hasAnyDescendant(t)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** Sam: search Movies & Series by name. */
    @Test
    fun searchFindsTitlesByName() {
        openLibrary()
        rule.onNodeWithTag("library_search_input").performTextInput("zzz")
        rule.waitUntil(5_000) { rule.textExists("No titles match this search.") && !rule.textExists("Test Film") }
        rule.onNodeWithTag("library_search_input").performTextClearance()
        rule.onNodeWithTag("library_search_input").performTextInput("FILM")
        rule.waitUntil(5_000) { shows("library_item_0", "Test Film") }
        // One search for both tabs.
        rule.onNodeWithTag("library_search_input").performTextClearance()
        rule.onNodeWithTag("library_search_input").performTextInput("show")
        rule.onNodeWithTag("library_tab_series").activate()
        rule.waitUntil(5_000) { shows("library_item_0", "Test Show") }
    }

    /** Sam: on the TV, the highlighted title shows what it's about beside the posters. */
    /** Whether the focused element is inside the node tagged [tag]. */
    private fun focusedIn(tag: String) =
        rule.onAllNodes(isFocused() and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The tag of what has the focus (for failure messages). */
    private fun focusedTag(): String = rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .firstNotNullOfOrNull { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag) } ?: "nothing"

    /** In a group's row: its posters, or its "Show all" below them (groups with few titles). */
    private fun inRow(name: String) = focusedIn("library_row_$name") || focusedTag() == "library_all_$name"

    /** Sam: Up from a lower row went to Watch now instead of the row above. */
    @Test
    fun upFromARowGoesToTheRowAbove() {
        openLibrary()
        // From the tabs, Down through the hero and the rows to the last group (Shorts).
        repeat(12) { if (!focusedIn("library_row_Shorts")) { Remote.down(); rule.waitForIdle() } }
        assertTrue("Down reached ${focusedTag()}", focusedIn("library_row_Shorts"))
        Remote.up()
        runCatching { rule.waitUntil(3_000) { inRow("Open Films") } }
        assertTrue("Up from Shorts went to ${focusedTag()}", inRow("Open Films"))
        // Through that row (its Show all, then its posters), then on to the row above it: never the hero.
        repeat(3) { if (inRow("Open Films")) { Remote.up(); rule.waitForIdle() } }
        runCatching { rule.waitUntil(3_000) { inRow("Films") } }
        assertTrue("Up from Open Films went to ${focusedTag()}", inRow("Films"))
    }

    /** Sam: Left opens the groups, like in Live TV; OK on one opens it. */
    @Test
    fun leftFromARowOpensTheGroups() {
        openLibrary()
        repeat(10) { if (!focusedIn("library_row_Films")) { Remote.down(); rule.waitForIdle() } }
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("library_drawer") }
        rule.waitForIdle()
        // It starts on Recently added; then the groups in the provider's order: Films, Open Films, Shorts.
        Remote.down(2)
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_all_screen") }
        rule.waitUntil(5_000) { shows("library_item_0", "Big Buck Bunny") }
    }

    /** A viewer's email (Harry): Left on the Movies tab did nothing; it opens the menu (Search, TV…) beside the groups. */
    @Test
    fun leftOnTheMoviesTabOpensTheMenuBesideTheGroups() {
        openLibrary()
        rule.onNodeWithTag("library_tab_movies").assertIsFocused()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("library_drawer") && rule.onAllNodesWithTagExists("rail_tv") }
        rule.waitForIdle()
        Remote.left() // from the groups to the menu
        rule.waitForIdle()
        assertTrue("the menu has the focus: ${focusedTag()}", focusedTag().startsWith("rail_"))
        Remote.up(4) // to the top of the menu, then down to TV
        rule.downToRail("rail_tv")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
    }

    /** A viewer's email (Harry): Settings → Remote buttons had no Movies & Series; a button can open it now. */
    @Test
    fun aRemoteButtonOpensMoviesAndSeries() {
        runBlocking { graph.settings.update { it.copy(buttonActions = mapOf(android.view.KeyEvent.KEYCODE_PROG_RED to "library")) } }
        rule.waitForIdle()
        Remote.press(android.view.KeyEvent.KEYCODE_PROG_RED)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") }
    }

    /** A viewer's email (Harry): Back from Movies & Series went to the TV guide; it goes back to the menu, on Movies & Series. */
    @Test
    fun backFromMoviesAndSeriesReturnsToTheMenu() {
        openLibrary()
        Remote.back()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_rail") }
        rule.waitForIdle()
        rule.onNodeWithTag("rail_library").assertIsFocused()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") }
    }

    /** GitHub #49 (and the owner): with a poster focused, its row's name above it stays in view, not under the hero. */
    @Test
    fun aFocusedRowsNameStaysInView() {
        openLibrary()
        repeat(8) { if (!focusedTag().startsWith("library_row_")) { Remote.down(); rule.waitForIdle() } }
        Thread.sleep(800)
        rule.waitForIdle()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-library-home.png").close()
        Thread.sleep(800)
        val rowTag = focusedTag().substringBefore("_item_")
        val list = rule.onNodeWithTag("library_rows").fetchSemanticsNode().boundsInRoot
        val row = rule.onNodeWithTag(rowTag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val nameRoom = with(rule.density) { 22.dp.toPx() }
        assertTrue("$rowTag's name is cut off: posters at ${row.top}, list from ${list.top}", row.top - list.top >= nameRoom)
    }

    @Test
    fun aHighlightedTitleShowsItsDescription() {
        openLibrary()
        // The grid with the panel: a row's "Show all".
        scrollToRow("c:Films")
        rule.onNodeWithTag("library_all_Films").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_all_screen") }
        rule.waitForIdle()
        // Down from the tabs, through the groups, to the first poster.
        val films = listOf("Test Film", "Big Buck Bunny", "Sintel", "Tears of Steel", "Elephants Dream")
        repeat(4) { if (films.none { shows("library_info", it) }) { Remote.down(); runCatching { rule.waitUntil(2_000) { films.any { shows("library_info", it) } } } } }
        repeat(5) { if (!shows("library_info", "Test Film")) { Remote.left(); runCatching { rule.waitUntil(1_000) { shows("library_info", "Test Film") } } } }
        rule.waitUntil(5_000) { shows("library_info", "Test Film") }
        rule.waitUntil(5_000) { shows("library_info", "A short test film.") && shows("library_info", "Drama") } // fetched from the provider
    }

    /** Sam: Recently added lists the newest films first. */
    @Test
    fun recentlyAddedListsTheNewestFilmsFirst() {
        runBlocking {
            val film = graph.db.vod().movie(playlistId, 501)!!
            graph.db.vod().upsertMoviesBlocking(
                listOf(
                    film.copy(streamId = 502, name = "Old Film", addedAt = 1_000L, sortIndex = film.sortIndex + 1),
                    film.copy(streamId = 503, name = "New Film", addedAt = System.currentTimeMillis(), sortIndex = film.sortIndex + 2),
                ),
            )
        }
        openLibrary()
        scrollToRow("c:Films")
        rule.onNodeWithTag("library_all_Films").activate()
        rule.waitUntil(5_000) { shows("library_item_0", "Test Film") }
        rule.onNodeWithTag("library_cat_recent").activate()
        rule.waitUntil(5_000) { shows("library_item_0", "New Film") && shows("library_item_1", "Tears of Steel") }
        rule.onNodeWithTag("library_cat_all").activate()
        rule.waitUntil(5_000) { shows("library_item_0", "Test Film") }
    }

    private fun openTestShow() {
        openLibrary()
        rule.onNodeWithTag("library_tab_series").activate()
        scrollToRow("c:Shows")
        rule.waitUntil(5_000) { shows("library_row_Shows_item_0", "Test Show") }
        rule.onNodeWithTag("library_row_Shows_item_0").activate()
        rule.waitUntil(5_000) { rule.textExists("Pilot") }
    }

    /** A whole season counts as watched at once. */
    @Test
    fun aSeasonMarkedWatchedShowsEveryEpisodeWatched() {
        openTestShow()
        rule.onNodeWithTag("series_season_watched").activate()
        rule.waitUntil(5_000) { rule.onAllNodes(androidx.compose.ui.test.hasText("Watched")).fetchSemanticsNodes().size >= 2 }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-season-watched.png").close(); Thread.sleep(800)
        org.junit.Assert.assertTrue("the button goes once all are watched", !rule.onAllNodesWithTagExists("series_season_watched"))
    }

    /** Episodes in the player jumps to another episode without leaving it. */
    @Test
    fun theEpisodesListInThePlayerPlaysAnotherEpisode() {
        openTestShow()
        rule.onNodeWithTag("series_episode_0").activate()
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("vod_player") && graph.player.engine.state.value.isPlaying }
        repeat(3) { if (!rule.onAllNodesWithTagExists("vod_episodes")) { Remote.down(); rule.waitForIdle() } }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("vod_episodes") }
        rule.onNodeWithTag("vod_episodes").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("vod_episodes_picker") && rule.onAllNodes(androidx.compose.ui.test.hasText("E2", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-episodes-picker.png").close(); Thread.sleep(800)
        rule.onAllNodes(androidx.compose.ui.test.hasText("E2", substring = true))[0].activate()
        rule.waitUntil(15_000) { graph.player.engine.currentUrl.orEmpty().contains("/series/u/p/702") && graph.player.engine.state.value.isPlaying }
    }

    /** The whole season downloads, one episode after another. */
    @Test
    fun aSeasonDownloadsEpisodeAfterEpisode() {
        try {
            runBlocking { graph.settings.update { it.copy(downloads = true) } }
            openTestShow()
            rule.onNodeWithTag("series_season_download").activate()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("series_download_when") }
            rule.onNode(androidx.compose.ui.test.hasText("Now")).activate()
            rule.waitUntil(10_000) { runBlocking { graph.db.recordings().observeAll().first() }.count { it.url?.contains("/series/") == true } >= 2 }
        } finally {
            runBlocking { graph.settings.update { it.copy(downloads = false) } }
        }
    }

    /** When an episode ends, the next one plays (Settings → Player can turn it off). */
    @Test
    fun theNextEpisodePlaysWhenOneEnds() {
        try {
            runBlocking { graph.settings.update { it.copy(autoNextEpisode = false) } }
            openLibrary()
            rule.onNodeWithTag("library_tab_series").activate()
            scrollToRow("c:Shows")
            rule.waitUntil(5_000) { shows("library_row_Shows_item_0", "Test Show") }
            rule.onNodeWithTag("library_row_Shows_item_0").activate()
            rule.waitUntil(5_000) { rule.textExists("Pilot") }
            fun playThePilotToItsEnd() {
                rule.onNodeWithTag("series_episode_0").activate()
                rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("vod_player") && graph.player.engine.state.value.isPlaying }
                org.junit.Assert.assertTrue(graph.player.engine.currentUrl.orEmpty(), graph.player.engine.currentUrl.orEmpty().contains("/series/u/p/701"))
                graph.player.vodEnded.value = true // the end of the episode, as the player reports it
            }
            // Off: back to the episodes.
            playThePilotToItsEnd()
            rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("vod_player") && rule.onAllNodesWithTagExists("series_episode_0") }
            // On (the default): the second episode follows.
            runBlocking { graph.settings.update { it.copy(autoNextEpisode = true) } }
            playThePilotToItsEnd()
            rule.waitUntil(15_000) {
                graph.player.engine.currentUrl.orEmpty().contains("/series/u/p/702") && rule.onAllNodesWithTagExists("vod_player") && graph.player.engine.state.value.isPlaying
            }
        } finally {
            runBlocking { graph.settings.update { it.copy(autoNextEpisode = true) } }
        }
    }

    @Test
    fun aSeriesListsItsEpisodesAndPlaysThem() {
        openLibrary()
        rule.onNodeWithTag("library_tab_series").activate()
        scrollToRow("c:Shows")
        rule.waitUntil(5_000) { shows("library_row_Shows_item_0", "Test Show") }
        rule.onNodeWithTag("library_row_Shows_item_0").activate()
        rule.waitUntil(5_000) { rule.textExists("Pilot") && rule.textExists("Second") }
        rule.onNodeWithTag("series_episode_1").activate()
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("vod_player") && graph.player.engine.state.value.isPlaying }
        org.junit.Assert.assertTrue(graph.player.engine.currentUrl.orEmpty(), graph.player.engine.currentUrl.orEmpty().contains("/series/u/p/702"))
    }
}

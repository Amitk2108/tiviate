package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.15: discussion #177's "Hide adult films and series" and discussion #176's search in descriptions, on the TV. */
@RunWith(AndroidJUnit4::class)
class Release0915Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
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
        scenario?.close()
        fixtures.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(600)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(600)
    }

    private fun openSettings() {
        rule.openCategories()
        rule.downUntilFocused("Settings") // the last entry; one press more goes round to the first ("Loop lists")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitForIdle()
    }

    @Test
    fun hideAdultIsInParentalControlAndReachesTheLists() {
        openSettings()
        rule.onNodeWithTag("section_parental").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_hide_adult") }
        shot("parental_hide_adult")
        rule.onNodeWithTag("setting_hide_adult").activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().hideAdult } }
        // The film and series lists read it from the database.
        rule.waitUntil(5_000) { runBlocking { graph.db.vod().isMarked(0, app.tiviate.data.LibraryRepository.ADULT_HIDDEN_KEY, app.tiviate.data.LibraryRepository.ADULT).first() } }
        shot("parental_hide_adult_on")
        rule.onNodeWithTag("setting_hide_adult").activate()
        rule.waitUntil(5_000) { runBlocking { !graph.db.vod().isMarked(0, app.tiviate.data.LibraryRepository.ADULT_HIDDEN_KEY, app.tiviate.data.LibraryRepository.ADULT).first() } }
    }

    @Test
    fun aWordFromADescriptionFindsTheProgrammeWithTheSettingOn() {
        openSettings()
        rule.onNodeWithTag("section_appearance").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_search_details") }
        rule.onNodeWithTag("setting_search_details").performScrollTo()
        shot("search_details_setting")
        rule.onNodeWithTag("setting_search_details").activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().searchDetails } }
        Remote.back()
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitForIdle()

        // The fixture guide's descriptions read "Episode 3 of Aurora News."; no title has "episode".
        rule.openCategories()
        // The walk down to Settings may have settled on a group, and the list opens there again: up to Search from wherever it is.
        rule.downUntilFocused("Search", press = { Remote.up() })
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_screen") }
        rule.waitForIdle()
        rule.onNodeWithTag("search_field").activate()
        rule.onNodeWithTag("search_field_input").performTextInput("episode")
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("search_programme_0") }
        shot("search_in_descriptions")
        assertTrue(rule.onAllNodesWithTagExists("search_programme_0"))
    }
}

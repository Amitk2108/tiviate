package app.tiviate

import android.os.Environment
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.24 and 0.9.25 on the TV: GitHub #105's "Save to Downloads", #197's Drive key from a phone, discussion #184's order of the leagues. */
@RunWith(AndroidJUnit4::class)
class Release0925Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val context get() = ApplicationProvider.getApplicationContext<TiviateApp>()

    private val espn = app.tiviate.data.SportsEndpoints.espn
    private val cricket = app.tiviate.data.SportsEndpoints.cricket

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        // Never the real ESPN from a test.
        app.tiviate.data.SportsEndpoints.espn = fixtures.url("/espn")
        app.tiviate.data.SportsEndpoints.cricket = fixtures.url("/espn/cricket/scorepanel")
    }

    @After
    fun tearDown() {
        app.tiviate.data.SportsEndpoints.espn = espn
        app.tiviate.data.SportsEndpoints.cricket = cricket
        scenario?.close()
        fixtures.shutdown()
        // The copy this test made, out of the TV's Download folder again.
        runCatching {
            context.contentResolver.delete(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(NAME),
            )
        }
    }

    /** GitHub #105 (Denio-7): a finished recording is copied to Download/Tiviate, where a file manager can move or share it. */
    @Test
    fun aFinishedRecordingIsSavedToDownloads() {
        val pid = runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            id
        }
        val file = java.io.File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), NAME)
        InstrumentationRegistry.getInstrumentation().context.assets.open("fixture/hls/video/seg00.ts").use { input -> file.outputStream().use { input.copyTo(it) } }
        val now = System.currentTimeMillis()
        runBlocking {
            graph.db.recordings().insert(
                RecordingEntity(playlistId = pid, stableKey = "k", channelName = "Aurora News", title = "Saved Show", startMs = now - 60_000, stopMs = now, status = RecordingStatus.DONE, path = file.path, bytes = file.length()),
            )
            graph.settings.update { it.copy(activePlaylistId = pid, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_recordings") }
        rule.onNodeWithTag("rail_recordings").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("recording_save_0") }
        rule.onNodeWithTag("recording_save_0").activate()
        rule.waitUntil(10_000) { rule.textExists("Download/${app.tiviate.APP_NAME}/$NAME") }
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/recording_saved.png").close()
        Thread.sleep(800)
        file.delete()
    }

    /** Fullscreen with the fixture list and [configure]d settings, then Settings. */
    private fun openSettings(configure: (app.tiviate.data.AppSettings) -> app.tiviate.data.AppSettings) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { configure(it.copy(activePlaylistId = id, startFullscreen = true)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        rule.openCategories()
        rule.downUntilFocused("Settings")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitForIdle()
    }

    private fun settingsNow() = runBlocking { graph.settings.settings.first() }

    /** GitHub #197 (Romerski): on a TV, the Google Drive client ID and secret are sent from a phone instead of typed. */
    @Test
    fun theDriveKeyCanComeFromThePhone() {
        openSettings { it.copy(syncMode = "drive") }
        rule.onNodeWithTag("section_sync").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_code") }
        org.junit.Assert.assertEquals(200, rule.sendFromPhone("drive_id" to "my-client-id.apps.googleusercontent.com", "drive_secret" to "my-secret"))
        rule.waitUntil(10_000) { settingsNow().let { it.syncDriveClientId == "my-client-id.apps.googleusercontent.com" && it.syncDriveClientSecret == "my-secret" } }
    }

    /** Discussion #184 (drnks1-rgb): Settings → Sports → Order of the leagues moves a league with the remote, and it is kept. */
    @Test
    fun theLeaguesCanBePutInOrder() {
        openSettings { it.copy(sports = it.sports.copy(sportsScores = true, sportsLeagues = setOf("soccer/eng.1", "basketball/nba"), sportsLeagueOrder = emptyList())) }
        rule.onNodeWithTag("section_sports").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_league_order") }
        rule.onNodeWithTag("setting_league_order").performScrollTo().activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("reorder_1") }
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("reorder_0").assertIsFocused() }.isSuccess }
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/league_order.png").close()
        fun shows(tag: String, text: String) = rule.onAllNodes(androidx.compose.ui.test.hasTestTag(tag) and androidx.compose.ui.test.hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
        Remote.ok() // picks the Premier League
        rule.waitUntil(3_000) { shows("reorder_0", "Moving") }
        Remote.down() // moves it below the NBA
        rule.waitUntil(3_000) { shows("reorder_1", "Moving") }
        Remote.ok() // puts it down
        rule.waitUntil(5_000) { settingsNow().sports.sportsLeagueOrder == listOf("basketball/nba", "soccer/eng.1") }
    }

    private companion object {
        const val NAME = "tiviate-test-recording.ts"
    }
}

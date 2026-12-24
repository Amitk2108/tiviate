package app.tiviate

import android.os.Environment
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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

/** 0.9.25 on the TV: GitHub #105's "Save to Downloads" for a finished recording. */
@RunWith(AndroidJUnit4::class)
class Release0925Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val context get() = ApplicationProvider.getApplicationContext<TiviateApp>()

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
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
        rule.waitUntil(10_000) { rule.textExists("Download/Tiviate/$NAME") }
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/recording_saved.png").close()
        Thread.sleep(800)
        file.delete()
    }

    private companion object {
        const val NAME = "tiviate-test-recording.ts"
    }
}

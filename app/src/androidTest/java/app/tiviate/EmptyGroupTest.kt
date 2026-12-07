package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.Category
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Crash reports from 0.8.0 (95 of 106): holding Up or Down in the TV guide of a group with no channels closed Tiviate. */
@RunWith(AndroidJUnit4::class)
class EmptyGroupTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    @Test
    fun holdingDownOrUpInAnEmptyGroupKeepsTheGuideOpen() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            // The guide opens on Favorites, and nothing is a favourite yet.
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = false, lastGroup = Category.remember(Category.Favorites)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.hold(KeyEvent.KEYCODE_DPAD_DOWN)
        Remote.hold(KeyEvent.KEYCODE_DPAD_UP)
        rule.waitForIdle()
        assertTrue("still on the guide", rule.onAllNodesWithTagExists("guide_screen"))
    }
}

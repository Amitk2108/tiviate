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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.24 on the TV: GitHub #172's remote button for a channel in Favorites. */
@RunWith(AndroidJUnit4::class)
class Release0924Test {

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

    /** GitHub #172 (351740531): on a box without number keys, a button set to "Favorites: channel 2" plays that favourite. */
    @Test
    fun aButtonPlaysTheChannelInThatPlaceOfFavorites() {
        val pid = runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            id
        }
        val channels = runBlocking { graph.channels.list(pid, Category.All) }
        runBlocking {
            graph.channels.toggleFavorite(pid, channels[2].stableKey)
            graph.channels.toggleFavorite(pid, channels[4].stableKey)
            graph.settings.update { it.copy(activePlaylistId = pid, startFullscreen = true, buttonActions = mapOf(KeyEvent.KEYCODE_PROG_RED to "favorite_2")) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.press(KeyEvent.KEYCODE_PROG_RED)
        rule.waitUntil(10_000) { graph.player.current.value?.stableKey == channels[4].stableKey }

        // Discussion #184: with the channel list open too, and tiviate://live closes the options.
        rule.runOnUiThread { graph.player.tune(channels[0], null) }
        rule.waitUntil(10_000) { graph.player.current.value?.stableKey == channels[0].stableKey }
        rule.openCategories()
        Remote.press(KeyEvent.KEYCODE_PROG_RED)
        rule.waitUntil(10_000) { graph.player.current.value?.stableKey == channels[4].stableKey }
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("channel_panel") }
        Remote.down()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("options_panel") }
        graph.openScreen.tryEmit(app.tiviate.ui.Screen.Player)
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("options_panel") }
    }
}

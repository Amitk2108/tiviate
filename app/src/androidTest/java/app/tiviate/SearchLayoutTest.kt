package app.tiviate

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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

/** GitHub #46: many channels found sit in columns of three, not in one long row. */
@RunWith(AndroidJUnit4::class)
class SearchLayoutTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Big", fixtures.url("/big.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    /** GitHub #52 (0.8.0, a Philips TV): the field filled the screen and hid the results; it stays one line tall. */
    @Test
    fun theFieldStaysOneLineTallAndTheResultsAreOnScreen() {
        rule.openCategories()
        Remote.up()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_screen") }
        rule.onNodeWithTag("search_field").activate()
        rule.onNodeWithTag("search_field_input").performTextInput("big")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_channel_0") }
        rule.waitForIdle()
        val field = rule.onNodeWithTag("search_field").fetchSemanticsNode().boundsInRoot
        assertTrue("one line tall, was ${field.height} px", field.height < 200f)
        rule.onNodeWithTag("search_channel_0").assertIsDisplayed()
    }

    /** GitHub #52 (SpainBoys): Down steps through every channel found, on into the next column, not only Right. */
    @Test
    fun downStepsThroughEveryChannelFound() {
        rule.openCategories()
        Remote.up()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_screen") }
        rule.onNodeWithTag("search_field").activate()
        rule.onNodeWithTag("search_field_input").performTextInput("big")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_channel_4") }
        rule.waitForIdle()
        rule.onNodeWithTag("search_channel_0").requestFocus()
        rule.waitForIdle()
        Remote.down(3) // 0 → 1 → 2, then the next column's first
        rule.waitForIdle()
        rule.onNodeWithTag("search_channel_3").assertIsFocused()
        Remote.up()
        rule.waitForIdle()
        rule.onNodeWithTag("search_channel_2").assertIsFocused()
    }

    @Test
    fun manyChannelsFoundStackInColumnsOfThree() {
        rule.openCategories() // on "All channels"; no guide, so Search is right above
        Remote.up()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_screen") }
        rule.onNodeWithTag("search_field").activate()
        rule.onNodeWithTag("search_field_input").performTextInput("big")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_channel_3") }
        rule.waitForIdle()
        fun box(i: Int) = rule.onNodeWithTag("search_channel_$i").fetchSemanticsNode().boundsInRoot
        assertEquals("the 2nd sits under the 1st", box(0).left, box(1).left, 2f)
        assertTrue("the 2nd sits under the 1st", box(1).top >= box(0).bottom - 1f)
        assertTrue("the 3rd sits under the 2nd", box(2).top >= box(1).bottom - 1f)
        assertTrue("the 4th starts the next column", box(3).left >= box(0).right - 1f)
        assertEquals("the 4th starts the next column", box(0).top, box(3).top, 2f)
    }
}

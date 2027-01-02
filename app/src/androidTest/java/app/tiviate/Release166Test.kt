package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 1.6.6: another playlist while the channel plays on (#242), the guide's text without a picture (D#227), leaving a film (#231). */
@RunWith(AndroidJUnit4::class)
class Release166Test {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val playing get() = graph.player.engine.state.value.isPlaying

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun addM3u(path: String, name: String): Long = runBlocking {
        val id = graph.playlists.addM3uUrl(name, fixtures.url(path), null, null)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        id
    }

    private fun launch(id: Long, fullscreen: Boolean = true) {
        runBlocking { graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = fullscreen, resumeOnPhone = !fullscreen, lastGroup = null) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { playing }
        rule.waitForIdle()
    }

    private fun active() = runBlocking { graph.settings.settings.first().activePlaylistId }
    private fun current() = graph.player.current.value

    private fun screenshot(name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-$name.png").close()
        Thread.sleep(800)
    }

    /** The list shows the other playlist, the channel plays on; Back brings its own playlist back. */
    @Test
    fun theListLooksIntoAnotherPlaylistWhileTheChannelPlaysOn() {
        val first = addM3u("/list.m3u", "Fixture")
        val second = addM3u("/repeats.m3u", "Second")
        launch(first)
        val channel = current()!!
        val starts = graph.player.engine.startCount
        rule.openCategories()
        rule.onNodeWithTag("rail_playlist_$second").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") && rule.textExists("News One") }
        rule.waitForIdle()
        screenshot("look-list")
        assertEquals("the channel stays", channel.id, current()?.id)
        assertEquals("and isn't started again", starts, graph.player.engine.startCount)
        assertTrue(playing)
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("channel_panel") }
        rule.waitUntil(5_000) { active() == first }
        assertEquals(channel.id, current()?.id)
        assertEquals(starts, graph.player.engine.startCount)
        // CH+ goes on in the channel's own list.
        Remote.up()
        rule.waitUntil(8_000) { current()?.id != channel.id }
        assertEquals(first, current()?.playlistId)
    }

    /** OK on a channel there plays it, and its playlist is the one in use from then on. */
    @Test
    fun okOnAChannelOfTheOtherPlaylistSwitches() {
        val first = addM3u("/list.m3u", "Fixture")
        val second = addM3u("/repeats.m3u", "Second")
        launch(first)
        rule.openCategories()
        rule.onNodeWithTag("rail_playlist_$second").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") && rule.textExists("News One") }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(8_000) { current()?.playlistId == second }
        rule.waitUntil(15_000) { playing }
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("channel_panel") }
        Thread.sleep(1_000)
        assertEquals(second, active())
    }

    /** The guide: the same, and back at the video the channel's own playlist is in use. */
    @Test
    fun theGuideLooksIntoAnotherPlaylistWhileTheChannelPlaysOn() {
        val first = addM3u("/list.m3u", "Fixture")
        val second = addM3u("/repeats.m3u", "Second")
        launch(first)
        val channel = current()!!
        val starts = graph.player.engine.startCount
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.onNodeWithTag("group_playlist_$second").activate()
        rule.waitUntil(5_000) { active() == second && rule.textExists("News One") }
        rule.waitForIdle()
        Thread.sleep(1_000)
        screenshot("look-guide")
        assertEquals(channel.id, current()?.id)
        assertEquals("the preview isn't started again", starts, graph.player.engine.startCount)
        assertTrue(playing)
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { active() == first }
        assertEquals(channel.id, current()?.id)
    }

    /** Discussion #227: only Aurora News' programmes have a picture; the others' text has the whole width. */
    @Test
    fun withoutAPictureTheTextHasTheWholeWidth() {
        val id = addM3u("/list.m3u", "Fixture")
        runBlocking { graph.settings.update { it.copy(guideSmallPreview = true) } }
        launch(id)
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("guide_programme_icon") }
        rule.waitForIdle()
        screenshot("guide-picture")
        assertFalse(rule.onAllNodesWithTagExists("guide_time_left"))
        Remote.down()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_programme_icon") }
        rule.waitForIdle()
        Thread.sleep(1_000)
        screenshot("guide-no-picture")
        assertFalse("no box for a picture there isn't", rule.onAllNodesWithTagExists("guide_time_ring"))
        assertTrue("the time left is a line", rule.onAllNodesWithTagExists("guide_time_left"))
        val text = rule.onNodeWithTag("guide_description").fetchSemanticsNode()
        assertTrue("the description isn't cut beside the small preview", text.size.height >= 14 * text.layoutInfo.density.density)
    }

    /** On a phone the list below the video shows the playlist picked, and the channel plays on. */
    @Test
    fun onAPhoneTheChannelPlaysOnToo() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        val first = addM3u("/list.m3u", "Fixture")
        val second = addM3u("/repeats.m3u", "Second")
        launch(first, fullscreen = false)
        val channel = current()!!
        val starts = graph.player.engine.startCount
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_playlist_chip") }
        rule.onNodeWithTag("phone_playlist_chip").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("choice_Second") }
        rule.onNodeWithTag("choice_Second").performClick()
        rule.waitUntil(5_000) { active() == second && rule.textExists("News One") }
        Thread.sleep(1_000)
        screenshot("look-phone")
        assertEquals(channel.id, current()?.id)
        assertEquals(starts, graph.player.engine.startCount)
        assertTrue(playing)
        rule.onNodeWithTag("phone_channel_0").performClick()
        rule.waitUntil(8_000) { current()?.playlistId == second && playing }
    }

    /** GitHub #231: after a film the video has a new layer, and the next channel shows its picture on it. */
    @Test
    fun aChannelPlaysOnTheNewLayerAfterAFilm() {
        val id = addM3u("/list.m3u", "Fixture")
        launch(id)
        val channel = current()!!
        val main = InstrumentationRegistry.getInstrumentation()
        main.runOnMainSync { graph.player.playVod(channel.streamUrl, "test", 0, null) }
        rule.waitUntil(15_000) { playing && graph.player.engine.state.value.channelKey == "vod:test" }
        main.runOnMainSync { graph.player.stopVod() }
        main.runOnMainSync { graph.player.tune(channel, null) }
        rule.waitUntil(15_000) { playing && graph.player.engine.state.value.channelKey == channel.stableKey }
        rule.waitUntil(15_000) { var shown = 0; main.runOnMainSync { shown = graph.player.engine.pictureCounts()?.second ?: 0 }; shown > 30 }
    }
}

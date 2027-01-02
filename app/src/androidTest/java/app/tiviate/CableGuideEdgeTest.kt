package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.GuideStyle
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The classic cable box guide with a long playlist, with nothing reachable, and with keys pressed fast. */
@RunWith(AndroidJUnit4::class)
class CableGuideEdgeTest {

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
        // The big guide is slow to serve on an emulator: a background retry of its download can still be running here,
        // and the server gives up waiting for it after 5 s. The test's checks are done by then.
        runCatching { fixtures.shutdown() }
    }

    private fun launch(list: String, offline: Boolean = false) {
        // Offline: the playlist is already saved, then its guide and streams stop answering.
        fixtures.failGuide = offline
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url(list), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, guideStyle = GuideStyle.CABLE) }
        }
        fixtures.failStreams = offline
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.current.value != null }
        rule.waitForIdle()
    }

    private fun openGuide() {
        rule.waitUntil(20_000) {
            if (!rule.onAllNodesWithTagExists("guide_screen")) Remote.right()
            rule.onAllNodesWithTagExists("guide_screen")
        }
    }

    private fun stillWorks() {
        rule.waitForIdle()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_cable_top") && rule.onAllNodesWithTagExists("guide_selected_row") }
    }

    @Test
    fun aLongPlaylistPagesAndScrolls() {
        launch("/bigguide.m3u")
        openGuide()
        stillWorks()
        repeat(30) { Remote.press(KeyEvent.KEYCODE_CHANNEL_DOWN) }
        stillWorks()
        Remote.hold(KeyEvent.KEYCODE_DPAD_DOWN)
        stillWorks()
        repeat(40) { Remote.press(KeyEvent.KEYCODE_CHANNEL_UP) } // past the top
        stillWorks()
    }

    /** A channel with no guide has no show to time: only its name, until the viewer moves to another half hour. */
    @Test
    fun aChannelWithoutAGuideShowsNoMadeUpTime() {
        launch("/ts.m3u")
        openGuide()
        stillWorks()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_cable_channel") }
        org.junit.Assert.assertFalse("no time for a show that isn't known", rule.onAllNodesWithTagExists("guide_cable_times"))
        Remote.press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) // two hours on: the slot picked there does show
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_cable_times") }
    }

    /** The biggest guide text with the small preview: the least room the style ever has. */
    @Test
    fun theBiggestTextAndTheSmallPreviewStillFit() {
        launch("/list.m3u")
        runBlocking { graph.settings.update { it.copy(guideFontSize = app.tiviate.data.FontSize.LARGEST, guideSmallPreview = true) } }
        openGuide()
        stillWorks()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_cable_footer") }
        fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertEquals(bounds("guide_screen").bottom, bounds("guide_cable_footer").bottom, 1f)
        org.junit.Assert.assertTrue("the preview's bar shows whole", bounds("guide_preview_channel").bottom <= bounds("guide_cable_header").top + 1f)
        repeat(5) { Remote.down() }
        stillWorks()
    }

    @Test
    fun fastRepeatedKeysAndBackRightAfterOpening() {
        launch("/list.m3u")
        openGuide()
        repeat(12) { Remote.down(); Remote.right(); Remote.up(); Remote.left() }
        rule.waitForIdle()
        repeat(4) { if (rule.onAllNodesWithTagExists("guide_screen")) { Remote.back(); rule.waitForIdle() } }
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_screen") }
    }

    @Test
    fun noGuideDataAndAFailingStreamStillShowTheChannels() {
        launch("/list.m3u", offline = true)
        openGuide()
        stillWorks()
        repeat(6) { Remote.down() }
        Remote.press(KeyEvent.KEYCODE_INFO) // nothing to describe
        Remote.right()
        Remote.ok()
        rule.waitForIdle()
        org.junit.Assert.assertNotNull(graph.player.current.value)
    }
}

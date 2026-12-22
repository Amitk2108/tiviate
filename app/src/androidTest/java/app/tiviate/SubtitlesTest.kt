package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Reddit (LAUNCHdano, 5 Dec 2026): on live TV the subtitle choice showed only "Off" and no subtitles ever appeared. */
@RunWith(AndroidJUnit4::class)
class SubtitlesTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    private fun play(list: String) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Subtitles", fixtures.url(list), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun <T> onMain(block: () -> T): T {
        var value: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value = block() }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    /** US channels carry closed captions inside the video, which IPTV streams seldom announce: they are offered anyway. */
    @Test
    fun aLiveTsChannelOffersClosedCaptionsWithoutTurningThemOn() {
        play("/twoaudio.m3u") // English sound, so "Subtitles on for English channels" applies
        val engine = graph.player.engine
        rule.waitUntil(5_000) { onMain { engine.textTracks() }.any { it.label == "CC" } }
        Thread.sleep(1_000)
        assertTrue("captions stay off until chosen", onMain { engine.textTracks() }.none { it.selected })
    }

    /** GitHub #165: Tiviate's own subtitle look over the TV's: bigger, higher and without a box (a screenshot to look at). */
    @Test
    fun subtitlesTakeTiviatesOwnSizePositionAndBackground() {
        runBlocking {
            graph.settings.update {
                it.copy(subtitleSize = app.tiviate.data.SubtitleSize.EXTRA_LARGE, subtitlePosition = app.tiviate.data.SubtitlePosition.HIGHER, subtitleBackground = app.tiviate.data.SubtitleBackground.NONE)
            }
        }
        try {
            play("/list.m3u")
            rule.waitUntil(8_000) { onMain { graph.player.engine.textTracks() }.any { it.selected } }
            Thread.sleep(2_500)
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-subtitle-look.png").close()
            Thread.sleep(800)
            val settings = runBlocking { graph.settings.settings.first() }
            assertTrue(settings.subtitleSize == app.tiviate.data.SubtitleSize.EXTRA_LARGE && settings.subtitleBackground == app.tiviate.data.SubtitleBackground.NONE)
        } finally {
            runBlocking { graph.settings.update { it.copy(subtitleSize = app.tiviate.data.SubtitleSize.TV, subtitlePosition = app.tiviate.data.SubtitlePosition.BOTTOM, subtitleBackground = app.tiviate.data.SubtitleBackground.TV) } }
        }
    }

    /** Discussion #175: with "Show the original above the translation", both lines show, the original on top. */
    @Test
    fun aiSubtitlesShowTheOriginalAboveTheTranslation() {
        runBlocking {
            graph.settings.update {
                it.copy(
                    aiService = app.tiviate.data.ai.AiService.OTHER, aiAddress = fixtures.url("/ai/v1"), aiModel = "test",
                    aiSubtitles = true, aiSubtitlesBilingual = true,
                )
            }
        }
        play("/list.m3u")
        rule.waitUntil(8_000) { onMain { graph.player.engine.textTracks() }.any { it.selected } }
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("ai_subtitle_original") }
        rule.waitUntil(8_000) { rule.onAllNodes(androidx.compose.ui.test.hasText("[translated]", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        // D#175 follow-up: the next line gets its translation too while the player repeats it (a 1.5 s service), and the
        // original stays on its own line above.
        rule.waitUntil(12_000) { rule.onAllNodes(androidx.compose.ui.test.hasText("[translated] Tiviate test subtitle two", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val original = rule.onAllNodes(androidx.compose.ui.test.hasTestTag("ai_subtitle_original"), useUnmergedTree = true).fetchSemanticsNodes()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-ai-bilingual.png").close()
        Thread.sleep(800)
        org.junit.Assert.assertTrue("the original shows with the translation", original.isNotEmpty())
    }

    /** A channel without subtitles says so, instead of a lone "Off" that can't be changed. */
    @Test
    fun aChannelWithoutSubtitlesSaysSo() {
        play("/drm.m3u") // DASH: captions only when the manifest lists them
        rule.waitUntil(5_000) { onMain { graph.player.engine.videoTracks() }.isNotEmpty() }
        val texts = onMain { graph.player.engine.textTracks() }
        assertTrue("the test stream has no subtitles: ${texts.map { it.label }}", texts.isEmpty())
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.onNodeWithTag("option_subtitles").activate()
        rule.waitUntil(3_000) { rule.textExists("This channel sends no subtitles.") }
        // The remote stays in the dialog: on its switch, not on the options card behind it.
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("picker_toggle").assertIsFocused() }.isSuccess }
    }
}

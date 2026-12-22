package app.tiviate

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.tiviate.data.AppSettings
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.12: the info bar's sound and subtitle languages (D#173) and the guide header's description (D#171). */
@RunWith(AndroidJUnit4::class)
class Release0912Test {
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

    private fun play(settings: (AppSettings) -> AppSettings = { it }) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { settings(it.copy(activePlaylistId = id, startFullscreen = true)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
    }

    private fun screenshot(name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-$name.png").close()
        Thread.sleep(800)
    }

    @Test
    fun theInfoBarNamesTheSoundAndSubtitleLanguages() {
        play()
        // The next channel: its info bar shows while its tracks arrive (English and German sound, English subtitles).
        Remote.up()
        rule.waitUntil(10_000) { rule.textExists("Audio: ") }
        rule.waitUntil(5_000) { rule.textExists("EN · DE") || rule.textExists("DE · EN") }
        screenshot("badges")
        rule.waitUntil(5_000) { rule.textExists("Subtitles: EN") }
    }

    @Test
    fun theGuideHeaderShowsTheDescriptionBesideTheSmallPreview() {
        play { it.copy(guideSmallPreview = true) }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("guide_description") }
        Thread.sleep(1_000)
        screenshot("guide-header")
    }
}

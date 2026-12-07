package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TOX3 reports (Go3 Sport HD, 5-6 Dec 2026): "no sound on some HD channels", "can't change the language". A live HLS
 * channel can send its sound as separate audio lists, one per language; it keeps both, Rewind live TV on or off.
 */
@RunWith(AndroidJUnit4::class)
class SeparateAudioTest {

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

    private fun <T> onMain(block: () -> T): T {
        var value: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value = block() }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    private fun playsInBothLanguages(rewind: Boolean) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Sports", fixtures.url("/sepaudio.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, liveRewind = rewind) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val engine = graph.player.engine
        val found = runCatching { rule.waitUntil(20_000) { engine.state.value.isPlaying && onMain { engine.audioTracks().size } == 2 } }.isSuccess
        assertTrue("both languages offered, got ${onMain { engine.audioTracks() }}\n${app.tiviate.data.EventLog.text().takeLast(800)}", found)
        val german = onMain { engine.audioTracks().first { it.language == "de" } }
        onMain { engine.selectAudio(german) }
        rule.waitUntil(10_000) { onMain { engine.audioTracks().firstOrNull { it.selected }?.language } == "de" && engine.state.value.let { it.isPlaying && !it.isBuffering } }
        assertEquals(null, engine.state.value.issue)
    }

    @Test
    fun aChannelWhoseSoundComesSeparatelyPlaysInBothLanguages() = playsInBothLanguages(rewind = false)

    @Test
    fun withRewindLiveTvOnItKeepsItsSoundAndLanguages() = playsInBothLanguages(rewind = true)
}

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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Reddit (Cool_Preference4053): changing the audio track of a live channel broke playback until the channel was changed. */
@RunWith(AndroidJUnit4::class)
class TrackChangeTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Two audio", fixtures.url("/twoaudio.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    private fun <T> onMain(block: () -> T): T {
        var value: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value = block() }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    @Test
    fun aLiveChannelPlaysOnInTheOtherAudioLanguage() {
        val engine = graph.player.engine
        rule.waitUntil(5_000) { onMain { engine.audioTracks().size } == 2 }
        val german = onMain { engine.audioTracks().first { it.language == "de" } }
        onMain { engine.selectAudio(german) }
        val playing = runCatching {
            rule.waitUntil(6_000) { onMain { engine.audioTracks().firstOrNull { it.selected }?.language } == "de" && engine.state.value.let { it.isPlaying && !it.isBuffering } }
        }.isSuccess
        val state = engine.state.value
        assertTrue("plays on in German: $state\n${app.tiviate.data.EventLog.text().takeLast(1_200)}", playing)
        assertEquals(null, state.issue)
    }

    /**
     * Reddit (Cool_Preference4053): with tunneled playback a track change broke playback on their TV, so the stream now
     * restarts in place. (The emulator has no tunneled decoder: this checks the restart keeps the chosen language.)
     */
    @Test
    fun withTunnelingOnTheOtherAudioLanguagePlaysAfterARestart() {
        runBlocking { graph.settings.update { it.copy(tunneling = true) } }
        val engine = graph.player.engine
        rule.waitUntil(15_000) { engine.state.value.isPlaying && onMain { engine.audioTracks().size } == 2 }
        val starts = engine.startCount
        val german = onMain { engine.audioTracks().first { it.language == "de" } }
        onMain { engine.selectAudio(german) }
        rule.waitUntil(10_000) { engine.startCount > starts } // restarted where it was
        rule.waitUntil(10_000) { onMain { engine.audioTracks().firstOrNull { it.selected }?.language } == "de" && engine.state.value.let { it.isPlaying && !it.isBuffering } }
        assertEquals(null, engine.state.value.issue)
    }
}

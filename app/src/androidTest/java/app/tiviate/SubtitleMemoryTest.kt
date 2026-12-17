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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #126 (zlxyc): the subtitles picked on a channel come back with it after zapping away, whatever the default. */
@RunWith(AndroidJUnit4::class)
class SubtitleMemoryTest {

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

    private fun subtitlesShown() = onMain { graph.player.engine.textTracks().any { it.selected } }

    /** Plays the first channel, applies [pick] there, zaps to the second and back; true when subtitles show again. */
    private fun zapAndBack(forAll: Boolean, pick: () -> Unit): Boolean {
        val id = runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, subtitlesForAll = forAll, englishSubtitles = false) }
            id
        }
        val (a, b) = runBlocking { graph.db.channels().allInPlaylist(id).sortedBy { it.number }.take(2) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        onMain { graph.player.tune(a, null) }
        rule.waitUntil(15_000) { graph.player.current.value?.id == a.id && onMain { graph.player.engine.textTracks().isNotEmpty() } }
        onMain(pick)
        onMain { graph.player.tune(b, null) }
        rule.waitUntil(15_000) { graph.player.current.value?.id == b.id && graph.player.engine.state.value.isPlaying }
        onMain { graph.player.tune(a, null) }
        rule.waitUntil(15_000) { graph.player.current.value?.id == a.id && graph.player.engine.state.value.isPlaying && onMain { graph.player.engine.textTracks().isNotEmpty() } }
        Thread.sleep(1_500) // the choice is put back as the tracks arrive
        return subtitlesShown()
    }

    @Test
    fun subtitlesTurnedOnStayOnWithTheChannel() {
        val shown = zapAndBack(forAll = false) { graph.player.engine.selectText(graph.player.engine.textTracks().first()) }
        assertTrue("the picked subtitles came back", shown)
    }

    /** GitHub #134 (zlxyc): the sound track picked on a channel comes back with it too. */
    @Test
    fun theSoundTrackPickedStaysWithTheChannel() {
        zapAndBack(forAll = false) {
            val german = graph.player.engine.audioTracks().first { it.language?.startsWith("de") == true }
            graph.player.engine.selectAudio(german)
        }
        rule.waitUntil(5_000) { onMain { graph.player.engine.audioTracks().firstOrNull { it.selected }?.language?.startsWith("de") == true } }
    }

    /** GitHub #137 (zlxyc): subtitles picked with "Turn on for all channels" left the sound track picked before alone. */
    @Test
    fun pickingSubtitlesKeepsThePickedSoundTrack() {
        zapAndBack(forAll = true) {}
        runBlocking { graph.settings.update { it.copy(preferredTextLanguage = "zz") } }
        Thread.sleep(500)
        onMain { graph.player.engine.selectAudio(graph.player.engine.audioTracks().first { it.language?.startsWith("de") == true }) }
        rule.waitUntil(5_000) { onMain { graph.player.engine.audioTracks().firstOrNull { it.selected }?.language?.startsWith("de") == true } }
        // As the subtitle picker does with "for all channels" on: the track, then its language saved for every channel.
        val text = onMain { graph.player.engine.textTracks().first() }
        onMain { graph.player.engine.selectText(text) }
        runBlocking { graph.settings.update { it.copy(preferredTextLanguage = text.language ?: "und") } }
        Thread.sleep(2_000)
        assertTrue("the sound track stayed", onMain { graph.player.engine.audioTracks().firstOrNull { it.selected }?.language?.startsWith("de") == true })
    }

    @Test
    fun subtitlesTurnedOffStayOffWithTheChannel() {
        val shown = zapAndBack(forAll = true) { graph.player.engine.selectText(null) }
        assertTrue("Off came back", !shown)
    }
}

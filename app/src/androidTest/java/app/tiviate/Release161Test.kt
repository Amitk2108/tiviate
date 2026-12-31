package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.EventLog
import app.tiviate.data.SyncProgress
import app.tiviate.data.TsReading
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** TVphile 1.6.1: plain TS channels hand the decoder whole pictures (WholePictures.kt), and the log says what a watched channel was given and showed. */
@RunWith(AndroidJUnit4::class)
class Release161Test {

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

    private fun play(path: String, wholePictures: Boolean = true): Long {
        val id = runBlocking {
            val id = graph.playlists.addM3uUrl("Live", fixtures.url(path), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, ts = TsReading(wholePictures = wholePictures)) }
            id
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        return id
    }

    private fun <T> onMain(block: () -> T): T {
        var value: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value = block() }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/$name.png").close()
        android.os.SystemClock.sleep(1_500)
    }

    /** The inputs the decoder got for each picture it showed, after a few seconds of a plain TS channel. */
    private fun inputsPerPicture(wholePictures: Boolean): Pair<Int, Int> {
        play("/livets.m3u", wholePictures)
        val engine = graph.player.engine
        // Read the old way, the emulator's own hardware decoder stops at once: the channel goes to a new one, then to software.
        rule.waitUntil(if (wholePictures) 15_000 else 40_000) { (onMain { engine.pictureCounts() }?.second ?: 0) >= 100 }
        return checkNotNull(onMain { engine.pictureCounts() })
    }

    @Test
    fun aPlainTsChannelGivesTheDecoderOneInputForEachPicture() {
        val (given, shown) = inputsPerPicture(wholePictures = true)
        // The decoder holds a few pictures it hasn't shown yet; before 1.6.1 it was given two or three inputs for each.
        assertTrue("$given inputs for $shown pictures shown", given in shown..(shown * 13 / 10 + 40))
    }

    @Test
    fun withTheSettingOffTheChannelIsReadAsBefore() {
        val (given, shown) = inputsPerPicture(wholePictures = false)
        assertTrue("it still plays: $given inputs for $shown pictures shown", shown >= 100 && given >= shown)
    }

    /** Reports go by themselves, said once at a start: on after OK, off after "Turn off", and not said again. */
    private fun answerTheNotice(choice: Int): Boolean {
        val context = ApplicationProvider.getApplicationContext<TiviateApp>()
        context.getSharedPreferences("reports_notice", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        play("/livets.m3u")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("reports_notice") }
        assertTrue("nothing is on before the answer", !runBlocking { graph.settings.settings.first().autoCrashReports })
        shot("reports_notice")
        repeat(choice) { Remote.down() }
        Remote.ok()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("reports_notice") }
        assertTrue("said once", !app.tiviate.data.Reports.noticeDue(context))
        android.os.SystemClock.sleep(500)
        return runBlocking { graph.settings.settings.first().autoCrashReports }
    }

    @Test
    fun theNoticeTurnsReportsOn() = assertTrue(answerTheNotice(choice = 0))

    @Test
    fun theNoticeCanTurnReportsOff() = assertTrue(!answerTheNotice(choice = 1))

    @Test
    fun theLogSaysWhatAWatchedChannelWasGivenAndShowed() {
        val id = play("/livets2.m3u")
        // The line is for channels watched ten seconds or longer.
        android.os.SystemClock.sleep(10_500)
        val other = runBlocking { graph.db.channels().allInPlaylist(id) }.first { it.stableKey != graph.player.current.value?.stableKey }
        onMain { graph.player.tune(other, null) }
        rule.waitUntil(5_000) { "Watched " in EventLog.text() }
        val line = EventLog.text().lines().last { "Watched " in it }
        assertNotNull(line, Regex("""Watched \d+ s: pictures \d+ in, \d+ shown, \d+ late \(\d+ in a row, \d+ jumps to a keyframe, \d+ never decoded\), \d+ skipped; .*screen [\d.]+ Hz""").find(line))
    }
}

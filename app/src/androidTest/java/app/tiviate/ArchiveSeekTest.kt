package app.tiviate

import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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

/**
 * GitHub #105 (report 304): an archive went back to 0:00 after a jump. An Xtream archive arrives as one .ts stream without a
 * length, which can't seek, and Media3 plays a jump in such a stream from its start. Tiviate reopens the archive from the new place.
 */
@RunWith(AndroidJUnit4::class)
class ArchiveSeekTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun focusedOn(title: String) = rule.onAllNodes(hasTestTag("guide_focused") and hasAnyDescendant(hasText(title)), useUnmergedTree = true)
        .fetchSemanticsNodes().isNotEmpty()

    /**
     * Report 325 (RWKomov): the server answers ?utc= with a short live-style list (a timeshift that slides on from where it
     * starts), so a jump 20 minutes in waited for data that never came. It reopens the link from there instead.
     */
    @Test
    fun aJumpPastAGrowingArchiveListReopensItThere() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Timeshift", fixtures.url("/edem325.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, leftToArchive = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("НТВ Show 3") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { focusedOn("НТВ Show 2") }
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null }
        val engine = graph.player.engine
        rule.waitUntil(20_000) { engine.state.value.isPlaying && engine.currentUrl.orEmpty().contains("/iptv/T0K325/77/index.m3u8?utc=") }
        val start = graph.player.catchup.value!!.startMs / 1000

        InstrumentationRegistry.getInstrumentation().runOnMainSync { engine.seekTo(20 * 60_000L) }

        rule.waitUntil(15_000) { "utc=${start + 1200}" in fixtures.archiveRequests }
        rule.waitUntil(15_000) { engine.state.value.isPlaying && !engine.state.value.isBuffering }
        var position = -1L
        InstrumentationRegistry.getInstrumentation().runOnMainSync { position = engine.seekInfo()?.positionMs ?: -1L }
        assertTrue("the bar is 20 minutes in ($position ms)", position in 20 * 60_000L..21 * 60_000L)
        assertTrue("still the archive", graph.player.catchup.value != null)
    }

    @Test
    fun aJumpInAnArchiveThatCantSeekReopensItThere() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Xtream archive", fixtures.url("/xtarch.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, leftToArchive = true, recordingAllowed = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("НТВ Show 3") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { focusedOn("НТВ Show 2") }
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null }
        val engine = graph.player.engine
        rule.waitUntil(20_000) { engine.state.value.isPlaying && engine.currentUrl.orEmpty().contains("/timeshift/ux/px/30/") }
        val programme = graph.player.catchup.value!!

        InstrumentationRegistry.getInstrumentation().runOnMainSync { engine.seekTo(20 * 60_000L) }

        fun minute(ms: Long) = java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.ROOT)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        rule.waitUntil(15_000) { "/timeshift/ux/px/10/${minute(programme.startMs + 20 * 60_000L)}/77.ts" in fixtures.archiveRequests }
        rule.waitUntil(15_000) { engine.state.value.isPlaying && !engine.state.value.isBuffering }
        var position = -1L
        InstrumentationRegistry.getInstrumentation().runOnMainSync { position = engine.seekInfo()?.positionMs ?: -1L }
        assertTrue("the bar is 20 minutes in, not back at the start ($position ms)", position in 20 * 60_000L..21 * 60_000L)
        assertTrue("still the archive", graph.player.catchup.value != null)
        assertTrue("the reopen is in the report", app.tiviate.data.EventLog.text().contains("Archive reopened 1200s in"))
        // +10 s: the link names no seconds, and its whole minute would send it back to 20:00; it goes on to 21:00 instead.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { engine.seekBy(10_000L) }
        rule.waitUntil(15_000) { "/timeshift/ux/px/9/${minute(programme.startMs + 21 * 60_000L)}/77.ts" in fixtures.archiveRequests }
        rule.waitUntil(15_000) { engine.state.value.isPlaying && !engine.state.value.isBuffering }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { position = engine.seekInfo()?.positionMs ?: -1L }
        assertTrue("forward, at 21 minutes ($position ms)", position in 21 * 60_000L..22 * 60_000L)
        // The bar, as the viewer sees it after the jump.
        Remote.ok()
        rule.waitForIdle()
        Thread.sleep(800)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/archive_seek.png").close()
        Thread.sleep(600)
        // Record takes the channel live, not the programme on screen: it isn't offered while an archive plays.
        // #105 (Denio-7): Record saves this programme from the archive (it used to record the channel live). The row only
        // composes what's on screen: step along until it shows.
        var steps = 0
        while (!rule.onAllNodesWithTagExists("option_record") && steps++ < 20) { Remote.right(); rule.waitForIdle() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/archive_options.png").close()
        Thread.sleep(600)
        assertTrue("Record is offered in the archive", rule.onAllNodesWithTagExists("option_record"))

        // And it saves the programme on screen from the archive: a recording of its times, downloaded from the archive link.
        rule.onNodeWithTag("option_record").activate()
        val graphDb = graph.db.recordings()
        rule.waitUntil(10_000) { runBlocking { graphDb.observeAll().first().any { it.url != null && it.startMs == programme.startMs && it.stopMs == programme.stopMs } } }
        val saved = runBlocking { graphDb.observeAll().first().first { it.url != null && it.startMs == programme.startMs } }
        rule.waitUntil(60_000) { runBlocking { graphDb.get(saved.id)?.let { it.bytes > 0 || it.status == app.tiviate.data.db.RecordingStatus.DONE } == true } }
        val done = runBlocking { graphDb.get(saved.id)!! }
        assertTrue("downloaded from the archive (${done.status}, ${done.bytes} bytes, ${done.error})", done.bytes > 0 && done.status != app.tiviate.data.db.RecordingStatus.FAILED)
    }
}

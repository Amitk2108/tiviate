package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.Recordings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 1.6.3: what the reports of 30 and 31 December and GitHub asked for. */
@RunWith(AndroidJUnit4::class)
class Release163Test {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val context get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val graph get() = context.graph
    private val engine get() = graph.player.engine

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun <T> onMain(block: () -> T): T {
        var out: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { out = runCatching(block) }
        return out!!.getOrThrow()
    }

    private fun sync(id: Long) = runBlocking {
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
    }

    private fun live(list: String) {
        sync(runBlocking { graph.playlists.addM3uUrl("Live", fixtures.url(list), null, null) })
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { engine.state.value.isPlaying }
    }

    private fun log() = app.tiviate.data.EventLog.text().takeLast(1_200)

    /** Report 507: a decoder that never returned held the playback thread, and with it every channel after. */
    @Test
    fun aHungPlayerGivesWayToANewOne() {
        live("/livets2.m3u")
        onMain { engine.hangPlayer(60_000) }
        rule.waitUntil(8_000) { "stopped answering" in log() }
        rule.waitUntil(15_000) { onMain { engine.pictureCounts()?.second ?: 0 } >= 50 }
        assertEquals(log(), null, engine.state.value.issue)
    }

    @Test
    fun leavingAChannelThatHungThePlayerPlaysTheNext() {
        live("/livets2.m3u")
        val other = runBlocking { graph.db.channels().allInPlaylist(graph.settings.settings.first().activePlaylistId!!) }.first { it.stableKey != graph.player.current.value?.stableKey }
        onMain { engine.hangPlayer(60_000) }
        Thread.sleep(4_000)
        onMain { graph.player.tune(other, null) }
        rule.waitUntil(6_000) { engine.state.value.isPlaying && onMain { engine.pictureCounts()?.second ?: 0 } >= 25 }
        assertTrue(log(), "a new one" in log())
    }

    /** Reports 500, 532, 564, 615: on some boxes the last channel's decoder took the next one's pictures and gave none. */
    @Test
    fun eachChannelPlaysWithADecoderOfItsOwn() {
        live("/livets2.m3u")
        val all = runBlocking { graph.db.channels().allInPlaylist(graph.settings.settings.first().activePlaylistId!!) }.take(2)
        fun decodersMadeByZapping(): Int = (0 until 4).sumOf { i ->
            onMain { graph.player.tune(all[i % 2], null) }
            Thread.sleep(500)
            rule.waitUntil(15_000) { engine.state.value.isPlaying && onMain { engine.pictureCounts()?.second ?: 0 } >= 10 }
            onMain { engine.videoDecodersMade() }
        }
        val handedOn = decodersMadeByZapping()
        onMain { engine.decoderEachChannel = true }
        val own = decodersMadeByZapping()
        assertTrue("made $handedOn without, $own with\n" + log(), own == 4 && handedOn < 4)
        assertEquals(log(), null, engine.state.value.issue)
    }

    /** Reports 579, 614: a slow box's mpv took longer than 1.5 s for one answer and was given up on for the whole run. */
    @Test
    fun aSlowSecondPlayerIsWaitedFor() {
        live("/twoaudio.m3u")
        onMain { engine.switchPlayer() }
        rule.waitUntil(20_000) { engine.onSecondPlayer && engine.state.value.isPlaying }
        onMain { engine.hangSecondPlayer(4_000) }
        onMain { engine.audioTracks() }
        Thread.sleep(9_000)
        assertTrue(log(), engine.onSecondPlayer && "stopped answering" !in log())
        assertTrue("it answers again", onMain { engine.audioTracks() }.isNotEmpty())
    }

    @Test
    fun theInfoBarShowsTheMeasuredBitrate() {
        live("/livets.m3u")
        rule.waitUntil(40_000) { engine.state.value.bitrateKbps != null }
        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(5_000) { rule.textExists("Mbps") }
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/r163-bitrate.png").close()
        Thread.sleep(1_000)
    }

    /** A film went back to its start when the player was made anew (another decoder, another speed). */
    @Test
    fun aFilmGoesOnWhereItWasWithANewPlayer() {
        val id = runBlocking { graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true) }
        sync(id)
        rule.waitUntil(15_000) { runBlocking { graph.db.vod().movie(id, 501) } != null }
        val p = runBlocking { graph.playlists.get(id) }!!
        val film = runBlocking { graph.db.vod().movie(id, 501) }!!
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { engine.state.value.isPlaying }
        onMain { graph.library.moviePlay(p, film, 0).let { graph.player.playVod(it.url, it.itemKey, 0, it.userAgent) } }
        rule.waitUntil(20_000) { engine.state.value.isPlaying && engine.currentUrl.orEmpty().contains("/movie/") && onMain { engine.seekInfo() }?.let { it.positionMs in 500..it.durationMs } == true }
        onMain { engine.seekTo(6_000) }
        rule.waitUntil(5_000) { engine.state.value.isPlaying && onMain { engine.seekInfo() }!!.positionMs >= 6_000 }
        onMain { engine.setSpeed(1.25f) }
        rule.waitUntil(10_000) { engine.state.value.isPlaying && onMain { engine.seekInfo() } != null }
        val at = onMain { engine.seekInfo()!!.positionMs }
        assertTrue("a new player was made\n${log()}", "sound decoded, no tunnelling" in log())
        assertTrue("it goes on: at $at", at >= 6_000)
    }

    /** Discussion #233: a typo in the portal's address emptied the whole form. */
    @Test
    fun changeDetailsKeepsWhatWasTyped() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_screen") }
        rule.onNodeWithTag("welcome_stalker").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("field_portal") }
        rule.onNodeWithTag("field_portal").activate()
        rule.onNodeWithTag("field_portal_input").performTextInput(fixtures.url("/wrong/"))
        rule.onNodeWithTag("field_mac").activate()
        rule.onNodeWithTag("field_mac_input").performTextInput("00:1A:79:00:00:09")
        rule.onNodeWithTag("save_playlist").activate()
        rule.waitUntil(40_000) { rule.onAllNodesWithTagExists("sync_error") }
        rule.waitUntil(5_000) { rule.textExists("Change details") }
        rule.onNode(androidx.compose.ui.test.hasText("Change details") and androidx.compose.ui.test.hasClickAction()).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("field_portal") }
        rule.waitUntil(5_000) { rule.textExists("/wrong/") && rule.textExists("00:1A:79:00:00:09") }
        rule.waitUntil(5_000) { runBlocking { graph.playlists.playlists.first() }.isEmpty() }
        Remote.back()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("welcome_screen") }
    }

    /** Report 594: recording a live Stalker channel ended at 0 MB, its link taken for a web address. */
    @Test
    fun aStalkerChannelRecords() {
        val id = runBlocking { graph.playlists.addStalker("Portal", fixtures.url("/c/"), "00:1A:79:00:00:01", null, null) }
        sync(id)
        val channel = runBlocking { graph.db.channels().allInPlaylist(id) }.first { it.name == fixtures.channelNames.first() }
        assertTrue(channel.streamUrl.startsWith("stalker://"))
        val now = System.currentTimeMillis()
        val rec = runBlocking { Recordings.schedule(context, channel, "Now", now, now + 15_000) }
        fun row() = runBlocking { graph.db.recordings().observeAll().first() }.single { it.id == rec }
        rule.waitUntil(60_000) { row().status == RecordingStatus.DONE || row().status == RecordingStatus.FAILED }
        assertEquals("${row()}\n${log()}", RecordingStatus.DONE, row().status)
        assertTrue(row().toString(), row().bytes > 10_000)
        runBlocking { Recordings.delete(context, rec) }
    }
}

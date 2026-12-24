package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * Discussion #184 (drnks1-rgb), #105 (RWKomov): the programme on air plays from its start through the channel's archive.
 * Options → From the start asks the Xtream archive for the programme up to "now", not for its whole length, and plays it.
 */
@RunWith(AndroidJUnit4::class)
class StartOverTest {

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

    @Test
    fun fromTheStartPlaysTheProgrammeOnAirFromTheArchiveUpToNow() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Xtream archive", fixtures.url("/xtarch.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        // The guide's half-hour programme on air (the fixture guide's slots start on the half hour).
        var onAir: app.tiviate.data.db.ProgrammeEntity? = null
        rule.waitUntil(20_000) {
            val ref = graph.player.current.value?.epgRef
            onAir = ref?.let { runBlocking { graph.channels.nowNext(listOf(it))[it]?.now } }
            onAir != null
        }
        val programme = onAir!!
        // The card shows once the programme began a minute ago.
        (programme.startMs + 61_000 - System.currentTimeMillis()).takeIf { it > 0 }?.let { Thread.sleep(it) }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("options_panel") }
        var steps = 0
        while (!rule.onAllNodesWithTagExists("option_start_over") && steps++ < 20) { Remote.right(); rule.waitForIdle() }
        val before = System.currentTimeMillis()
        rule.onNodeWithTag("option_start_over").activate()

        rule.waitUntil(10_000) { graph.player.catchup.value != null }
        val playing = graph.player.catchup.value!!
        assertEquals("the programme on air, start to end", programme.startMs to programme.stopMs, playing.startMs to playing.stopMs)
        rule.waitUntil(20_000) { fixtures.archiveRequests.isNotEmpty() }
        val after = System.currentTimeMillis()
        val link = fixtures.archiveRequests.first()
        fun minute(ms: Long) = java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.ROOT)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        assertTrue("from the programme's start: $link", link.endsWith("/${minute(programme.startMs)}/77.ts"))
        // Xtream names whole minutes, rounded up: up to the moment the card was picked, not the programme's 30 minutes.
        fun minutesTo(t: Long) = (t / 1000 - programme.startMs / 1000 + 59) / 60
        val minutes = Regex("""/timeshift/ux/px/(\d+)/""").find(link)!!.groupValues[1].toLong()
        assertTrue("up to now: $minutes min in $link", minutes in minutesTo(before)..minutesTo(after))

        val engine = graph.player.engine
        rule.waitUntil(20_000) { engine.state.value.isPlaying && engine.currentUrl.orEmpty().contains("/timeshift/ux/px/") && graph.player.catchup.value != null }
    }
}

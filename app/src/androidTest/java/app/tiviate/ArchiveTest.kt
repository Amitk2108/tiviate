package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * GitHub issue #4, with the remote: the reporter's playlist line (Cyrillic name, no tvg-id,
 * `catchup="flussonic" catchup-days="3"`) and "Left goes back to aired programmes" turned on.
 */
@RunWith(AndroidJUnit4::class)
class ArchiveTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Flussonic", fixtures.url("/flussonic.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, leftToArchive = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        // "НТВ HD" finds its own programmes by name (not those of "Первый канал HD", listed first).
        rule.waitUntil(5_000) { rule.textExists("НТВ Show 3") } // on air
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    private fun focusedOn(title: String) = rule.onAllNodes(hasTestTag("guide_focused") and hasAnyDescendant(hasText(title)), useUnmergedTree = true)
        .fetchSemanticsNodes().isNotEmpty()

    @Test
    fun leftGoesToWhatAiredWhichPlaysFromTheFirstArchiveLinkTheServerKnows() {
        Remote.left()
        rule.waitUntil(3_000) { focusedOn("НТВ Show 2") }
        assertTrue("↺ on what aired", rule.onAllNodesWithContentDescriptionExists("Catch-up"))
        assertFalse("no groups column", rule.onAllNodesWithTagExists("guide_groups"))
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null && !rule.onAllNodesWithTagExists("guide_screen") }
        // The server answers the archive- and index- links with a page, as the reporter's does.
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying && graph.player.engine.currentUrl.orEmpty().contains("/channel/n595c8c2e/timeshift_abs-") }
        assertTrue("the token stays on the link", graph.player.engine.currentUrl.orEmpty().endsWith("?q=a"))
        // GitHub reports #229: the info bar names the programme watched from the archive, not the one on air.
        Remote.press(android.view.KeyEvent.KEYCODE_INFO)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("zap_banner") }
        rule.waitUntil(3_000) { rule.onAllNodes(hasTestTag("zap_banner") and hasAnyDescendant(hasText("НТВ Show 2")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("not the show on air", rule.onAllNodes(hasTestTag("zap_banner") and hasAnyDescendant(hasText("НТВ Show 3")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    /** GitHub #153: while a programme plays from the archive, the channel list's programmes start on it, not on what's live. */
    @Test
    fun theChannelListShowsTheArchivedProgrammeThatPlays() {
        Remote.left()
        rule.waitUntil(3_000) { focusedOn("НТВ Show 2") }
        Remote.ok()
        rule.waitUntil(20_000) { graph.player.catchup.value != null && graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.down()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("option_channels") }
        rule.waitForIdle()
        // Focus starts on Play/Pause, after it.
        repeat(12) { if (runCatching { rule.onNode(hasTestTag("option_channels")).assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_programme_about") }
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasTestTag("channel_programme_about") and hasText("Episode 2 of", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun aLongLeftOpensTheGroups() {
        Remote.hold(KeyEvent.KEYCODE_DPAD_LEFT)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
    }

    @Test
    fun theGuideReachesAsFarBackAsTheArchiveAlsoWhereItHasNoProgrammes() {
        Remote.press(KeyEvent.KEYCODE_MEDIA_REWIND, 14) // 28 hours back: more than the one day kept by default
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { graph.player.catchup.value != null && !rule.onAllNodesWithTagExists("guide_screen") }
        val start = graph.player.catchup.value!!.startMs
        assertTrue("over a day ago", start < System.currentTimeMillis() - 25 * 3_600_000L)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
    }
}

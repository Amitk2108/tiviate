package app.tiviate

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Owner (7 Dec 2026, a phone): "Send a report to the developer" opened a sheet only a sliver high and see-through. */
@RunWith(AndroidJUnit4::class)
class PhoneReportTest {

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

    @Test
    fun theReportSheetOpensFullyOverTheAboutPage() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        runBlocking {
            val id = graph.playlists.addM3uUrl("My IPTV", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_home") }
        rule.onNodeWithTag("tab_settings").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("section_about") }
        rule.onNodeWithTag("section_about").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("about_send_report") }
        rule.onNodeWithTag("about_send_report").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("report_note") }
        rule.waitForIdle()
        rule.onNodeWithTag("report_note").assertIsDisplayed()
        val note = rule.onNodeWithTag("report_note").fetchSemanticsNode().boundsInRoot
        assertTrue("the note field has room, was ${note.height} px high", note.height > 60f)
        rule.onNodeWithTag("report_send").assertIsDisplayed()
    }
}

package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import app.tiviate.data.ai.AiService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Ask Tiviate" with a made-up AI service on the test server: opened from the guide's side menu, a question changes a
 * setting with Undo, an explanation offers Open it, and without a service the screen offers to set one up.
 */
@RunWith(AndroidJUnit4::class)
class AssistantTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        runBlocking { graph.settings.update { it.copy(aiService = AiService.OFF, aiAddress = null, aiModel = null, aiKey = null, subtitleSize = app.tiviate.data.SubtitleSize.TV) } }
        graph.assistant.newConversation()
        fixtures.shutdown()
    }

    private fun start(service: AiService = AiService.OTHER) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update {
                it.copy(activePlaylistId = id, startFullscreen = true, aiService = service, aiAddress = fixtures.url("/ai/v1"), aiModel = "fixture-small", aiChangesSettings = true)
            }
        }
        graph.assistant.newConversation()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        // Fullscreen → guide → groups → side menu → Ask Tiviate (just above TV).
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_assistant") }
        rule.waitForIdle()
        Remote.up()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("rail_assistant").assertIsFocused() }.isSuccess }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("assistant_screen") }
        rule.waitForIdle()
    }

    private fun ask(text: String) {
        rule.onNodeWithTag("assistant_field_input").performTextInput(text)
        rule.onNodeWithTag("assistant_send").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("assistant_answer").fetchSemanticsNodes().isNotEmpty() && !rule.onAllNodesWithTagExists("assistant_working") }
        rule.waitForIdle()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(600)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(600)
    }

    @Test
    fun aQuestionChangesASettingAndUndoPutsItBack() {
        start()
        shot("assistant_empty")
        ask("make the subtitles bigger")
        assertTrue(rule.textExists("Subtitles are Large now."))
        assertEquals(app.tiviate.data.SubtitleSize.LARGE, runBlocking { graph.settings.settings.first().subtitleSize })
        // What went to the AI: the system prompt with the settings, the tools, and the question with the time and channel.
        val first = fixtures.aiRequests.first()
        val messages = first.getJSONArray("messages")
        assertTrue(messages.getJSONObject(0).getString("content").contains("setting_subtitle_size | Subtitle size"))
        assertTrue(messages.getJSONObject(1).getString("content").contains("make the subtitles bigger"))
        assertTrue(messages.getJSONObject(1).getString("content").startsWith("[Now: "))
        assertEquals("fixture-small", first.getString("model"))
        shot("assistant_changed")
        rule.onNodeWithTag("assistant_undo").performClick()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().subtitleSize } == app.tiviate.data.SubtitleSize.TV }
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasText("Undone", substring = true)).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun anExplanationOffersToOpenTheSetting() {
        start()
        ask("how do I hide radar?")
        assertTrue(rule.textExists("Radar is in Settings, under TV guide."))
        rule.onNodeWithTag("assistant_open").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") && rule.onAllNodesWithTagExists("setting_show_radar") }
    }

    /**
     * The real service, only when a key is given (never in CI):
     * -Pandroid.testInstrumentationRunnerArguments.aiKey=… [aiService=CLAUDE] [aiModel=claude-haiku-5-5]
     */
    @Test
    fun aRealServiceAnswersAndChangesTheSetting() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        val key = args.getString("aiKey")
        org.junit.Assume.assumeTrue("no aiKey", !key.isNullOrBlank())
        val service = AiService.valueOf(args.getString("aiService") ?: "CLAUDE")
        start(service)
        runBlocking { graph.settings.update { it.copy(aiKey = key, aiAddress = null, aiModel = args.getString("aiModel") ?: "claude-haiku-5-5") } }
        rule.onNodeWithTag("assistant_field_input").performTextInput("make the subtitles bigger")
        rule.onNodeWithTag("assistant_send").performClick()
        rule.waitUntil(90_000) { rule.onAllNodesWithTag("assistant_answer").fetchSemanticsNodes().isNotEmpty() && !rule.onAllNodesWithTagExists("assistant_working") }
        rule.waitForIdle()
        shot("assistant_real")
        val size = runBlocking { graph.settings.settings.first().subtitleSize }
        assertTrue("bigger: $size", size in setOf(app.tiviate.data.SubtitleSize.MEDIUM, app.tiviate.data.SubtitleSize.LARGE, app.tiviate.data.SubtitleSize.EXTRA_LARGE))
        assertTrue(rule.onAllNodesWithTagExists("assistant_undo"))
    }

    /** A playback problem: the answer offers "Send a report to the developer", which sends the log with the question. */
    @Test
    fun aPlaybackProblemOffersAReportToTheDeveloper() {
        app.tiviate.data.Reports.relay = fixtures.url("/").trimEnd('/') // never the real relay from a test
        try {
            start()
            ask("why does it keep stopping?")
            assertTrue(rule.textExists("The server stopped sending the picture. If it keeps happening, send a report."))
            assertTrue("one report button", !rule.onAllNodesWithTagExists("assistant_report"))
            shot("assistant_problem")
            rule.onNodeWithTag("assistant_problem_report").performClick()
            rule.waitUntil(10_000) { fixtures.reports.isNotEmpty() }
            val sent = fixtures.reports.first()
            assertTrue(sent, sent.contains("[Ask Tiviate] playback problem") && sent.contains("why does it keep stopping?"))
        } finally {
            app.tiviate.data.Reports.relay = app.tiviate.data.Reports.RELAY
        }
    }

    @Test
    fun withoutAServiceItOffersToSetOneUp() {
        start(AiService.OFF)
        assertTrue(rule.onAllNodesWithTagExists("assistant_setup"))
        shot("assistant_setup")
        rule.onNodeWithTag("assistant_setup").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_ai_service") }
    }
}

package app.tiviate.data.ai

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The real AI with Tiviate's own system prompt and tools: does it pick the right tool for what viewers say? Runs only
 * with a key (never in CI): TIVIATE_AI_KEY=… [TIVIATE_AI_SERVICE=CLAUDE|OPENAI|…] [TIVIATE_AI_MODEL=…] gradlew testDebugUnitTest
 * --tests '*AssistantLiveTest*'. Each run costs a few cents at most on that account.
 */
@RunWith(RobolectricTestRunner::class)
class AssistantLiveTest {
    private val key: String? = System.getenv("TIVIATE_AI_KEY")
    private val service = System.getenv("TIVIATE_AI_SERVICE")?.let { AiService.valueOf(it) } ?: AiService.CLAUDE
    private val model = System.getenv("TIVIATE_AI_MODEL") ?: service.defaultModel ?: "claude-haiku-5-5"
    private val address = System.getenv("TIVIATE_AI_ADDRESS") ?: service.address!!

    private fun chat(): AiChat {
        assumeTrue("no TIVIATE_AI_KEY", !key.isNullOrBlank())
        val system = Assistant.systemPrompt("a TV")
        return if (service.isClaude) ClaudeChat(OkHttpClient(), key!!, model, system, Assistant.TOOLS, address)
        else OpenAiChat(OkHttpClient(), key, model, system, Assistant.TOOLS, address)
    }

    private val now = "[Now: Monday 21 December 2026, 20:15 (Europe/London). On screen: Ask Tiviate. Playing: Aurora News.]\n"

    private fun firstCall(question: String): ToolCall = runBlocking {
        val reply = chat().ask(now + question)
        assertTrue("expected a tool for \"$question\", got: $reply", reply is AiReply.Tools)
        (reply as AiReply.Tools).calls.first().also { println("\"$question\" → ${it.name} ${it.input}") }
    }

    /** The tools it asks for over a few rounds, given made-up results: [answers] per tool name, else "Done.". */
    private fun calls(question: String, answers: Map<String, String> = emptyMap()): List<ToolCall> = runBlocking {
        val chat = chat()
        val seen = mutableListOf<ToolCall>()
        var reply = chat.ask(now + question)
        var rounds = 0
        while (reply is AiReply.Tools && rounds++ < 4) {
            seen += reply.calls
            reply = chat.answer(reply.calls.map { ToolResult(it.id, answers[it.name] ?: "Done.") })
        }
        println("\"$question\" → ${seen.joinToString { "${it.name} ${it.input}" }} → ${(reply as? AiReply.Done)?.text}")
        seen
    }

    private val sizeDetails = mapOf(
        "setting_details" to """{"name":"Subtitle size","where":"Settings › Playback › More › Subtitle size","now":"TV setting","choices":"TV (TV setting), SMALL (Small), MEDIUM (Medium), LARGE (Large), EXTRA_LARGE (Extra large)"}""",
        "change_setting" to "Changed Subtitle size from TV setting to Large. The viewer can undo it.",
    )

    @Test
    fun biggerSubtitlesChangeTheSubtitleSize() {
        val change = calls("make the subtitles bigger", sizeDetails).first { it.name == "change_setting" }
        assertEquals("setting_subtitle_size", change.input.getString("id"))
        assertTrue(change.input.getString("value"), change.input.getString("value") in setOf("MEDIUM", "LARGE", "EXTRA_LARGE", "Medium", "Large", "Extra large"))
    }

    @Test
    fun aPlainChangeNeedsNoLookingFirst() {
        val call = firstCall("turn off the clock in the corner")
        assertEquals("change_setting", call.name)
    }

    @Test
    fun howToQuestionsPointAtTheSetting() {
        val call = firstCall("how do I get rid of Radar in the menu?")
        assertTrue(call.name, call.name in setOf("setting_details", "change_setting"))
        assertEquals("setting_show_radar", call.input.getString("id"))
    }

    @Test
    fun playingAChannelSearchesFirst() {
        val call = firstCall("put BBC One on")
        assertEquals("search", call.name)
        assertTrue(call.input.getString("query"), "bbc" in call.input.getString("query").lowercase())
    }

    /** Everyday requests across the app: the first tool the AI reaches for. */
    @Test
    fun everyKindOfRequestFindsItsTool() {
        assumeTrue("no TIVIATE_AI_KEY", !key.isNullOrBlank())
        val cases = listOf(
            "add BBC One to my favourites" to setOf("search", "favourite"),
            "turn the subtitles off" to setOf("player"),
            "switch the sound to English" to setOf("player"),
            "turn the TV off in 30 minutes" to setOf("player"),
            "what was I watching?" to setOf("library", "previous_channel"),
            "record every episode of MasterChef" to setOf("search"),
            "what's the score in the Arsenal game?" to setOf("sports"),
            "what just started?" to setOf("radar"),
            "when does my subscription end?" to setOf("playlists"),
            "is there a newer version of the app?" to setOf("app_info"),
            "go back to the channel I was watching before" to setOf("previous_channel"),
            "play channel 5" to setOf("play", "search"), // "Channel 5" is also a channel's name
            "show me the sports channels" to setOf("groups", "search"),
            "start this programme from the beginning" to setOf("player"),
            "skip forward 30 seconds" to setOf("player"),
            "play this at one and a half speed" to setOf("player"),
            "try another link for this channel, it keeps freezing" to setOf("player", "playback_check"),
            "put this in picture in picture" to setOf("player"),
            "play my recording of MasterChef" to setOf("recordings_and_reminders"),
            "show BBC One and Sky News together" to setOf("search"),
            "hide the adult group" to setOf("organise", "groups"),
            "which channels have no TV guide?" to setOf("channels_without_guide"),
            "play the next episode of Friends" to setOf("search", "library"),
            "change the app language to German" to setOf("change_setting", "setting_details"),
            "open this channel in VLC" to setOf("player"),
        )
        val wrong = cases.mapNotNull { (q, tools) ->
            val call = runCatching { firstCall(q) }.getOrNull()
            if (call == null || call.name !in tools) "\"$q\" → ${call?.name} (wanted $tools)" else null
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun aChannelThatWontPlayIsChecked() {
        assertEquals("playback_check", firstCall("why does this channel keep stopping?").name)
    }

    @Test
    fun itAnswersInTheViewersLanguageAfterTheTool() = runBlocking {
        val chat = chat()
        var reply = chat.ask(now + "Mach bitte die Untertitel größer")
        val asked = mutableListOf<String>()
        var rounds = 0
        while (reply is AiReply.Tools && rounds++ < 4) {
            asked += reply.calls.map { it.name }
            reply = chat.answer(reply.calls.map { ToolResult(it.id, sizeDetails[it.name] ?: "Done.") })
        }
        assertTrue("changed it: $asked", "change_setting" in asked)
        val text = (reply as AiReply.Done).text
        println("German answer: $text")
        assertTrue(text, text.isNotBlank() && text.length < 400)
        assertTrue("answers in German: $text", Regex("(?i)untertitel|größer|groß|geändert|eingestellt").containsMatchIn(text))
    }

    @Test
    fun aFullConversationPlaysWhatItFinds() = runBlocking {
        val chat = chat()
        var reply = chat.ask(now + "I want to watch the football match tonight")
        val asked = mutableListOf<String>()
        var rounds = 0
        while (reply is AiReply.Tools && rounds++ < 5) {
            reply = chat.answer(
                reply.calls.map { c ->
                    asked += c.name
                    ToolResult(
                        c.id,
                        when (c.name) {
                            "search", "whats_on" -> """{"channels":[{"channel_id":7,"name":"Beacon Sports","number":2,"on_now":"Premier League: Arsenal v Spurs (20:00–22:00)"}],
                                "on_now_and_soon":[{"title":"Premier League: Arsenal v Spurs","channel":"Beacon Sports","channel_id":7,"when":"today 20:00–22:00","start_ms":1798488000000}]}"""
                            "play" -> "Playing Beacon Sports."
                            else -> "Done."
                        },
                    )
                },
            )
        }
        println("tools: $asked; answer: ${(reply as? AiReply.Done)?.text}")
        assertTrue("looked it up: $asked", asked.first() in setOf("search", "whats_on", "sports", "radar"))
        assertTrue("played it: $asked", "play" in asked)
    }
}

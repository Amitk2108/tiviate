package app.tiviate.data.ai

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The two connectors against a test server: the tool loop in each service's own format, and errors in plain kinds. */
@RunWith(RobolectricTestRunner::class)
class AiChatTest {
    private val server = MockWebServer().apply { start() }
    private val http = OkHttpClient()
    private val tools = Assistant.TOOLS
    private val address = server.url("/v1").toString().trimEnd('/')

    @After fun stop() = server.shutdown()

    @Test
    fun claudeRunsAToolAndSendsItsThinkingBackUnchanged() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"type":"message","stop_reason":"tool_use","content":[
                    {"type":"thinking","thinking":"","signature":"sig-1"},
                    {"type":"tool_use","id":"toolu_1","name":"change_setting","input":{"id":"setting_subtitle_size","value":"LARGE"}}]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"type":"message","stop_reason":"end_turn","content":[{"type":"text","text":"Subtitles are bigger now."}]}"""))
        val chat = ClaudeChat(http, "key-1", "claude-haiku-5-5", "system words", tools, address)

        val first = chat.ask("make the subtitles bigger") as AiReply.Tools
        assertEquals("change_setting", first.calls.single().name)
        assertEquals("LARGE", first.calls.single().input.getString("value"))
        val sent = server.takeRequest()
        assertEquals("/v1/messages", sent.path)
        assertEquals("key-1", sent.getHeader("x-api-key"))
        assertEquals(ClaudeChat.API_VERSION, sent.getHeader("anthropic-version"))
        val body = JSONObject(sent.body.readUtf8())
        assertEquals("system words", body.getString("system"))
        assertEquals(tools.size, body.getJSONArray("tools").length())
        assertEquals("low", body.getJSONObject("output_config").getString("effort"))
        assertFalse("Haiku has no server-side fallback", body.has("fallbacks"))

        val done = chat.answer(listOf(ToolResult("toolu_1", "Changed Subtitle size"))) as AiReply.Done
        assertEquals("Subtitles are bigger now.", done.text)
        val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals(3, messages.length())
        val assistantTurn = messages.getJSONObject(1).getJSONArray("content")
        assertEquals("sig-1", assistantTurn.getJSONObject(0).getString("signature"))
        val result = messages.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", result.getString("type"))
        assertEquals("toolu_1", result.getString("tool_use_id"))
    }

    @Test
    fun claudeOpusAsksForTheServerSideFallback() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"stop_reason":"end_turn","content":[{"type":"text","text":"Hi"}]}"""))
        ClaudeChat(http, "k", "claude-opus-5-5", "s", tools, address).ask("hi")
        val sent = server.takeRequest()
        assertEquals("server-side-fallback-2026-07-01", sent.getHeader("anthropic-beta"))
        assertEquals("default", JSONObject(sent.body.readUtf8()).getString("fallbacks"))
    }

    @Test
    fun aRefusalIsAnErrorAndLeavesTheConversationClean() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"stop_reason":"refusal","content":[]}"""))
        server.enqueue(MockResponse().setBody("""{"stop_reason":"end_turn","content":[{"type":"text","text":"ok"}]}"""))
        val chat = ClaudeChat(http, "k", "claude-haiku-5-5", "s", tools, address)
        try { chat.ask("bad"); fail("no refusal") } catch (e: AiException) { assertEquals(AiException.Kind.REFUSED, e.kind) }
        server.takeRequest()
        chat.ask("fine")
        assertEquals(1, JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages").length())
    }

    @Test
    fun openAiStyleToolCallsWithoutIdsGetOneAndReasoningStaysOut() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"reasoning_content":"long thoughts",
                    "tool_calls":[{"type":"function","function":{"name":"search","arguments":"{\"query\":\"BBC One\"}"}}]}}]}""",
            ),
        )
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Playing BBC One."}}]}"""))
        val chat = OpenAiChat(http, "sk-1", "some-model", "system words", tools, address)

        val first = chat.ask("play bbc one") as AiReply.Tools
        val call = first.calls.single()
        assertEquals("search", call.name)
        assertEquals("BBC One", call.input.getString("query"))
        assertTrue(call.id.isNotEmpty())
        val sent = server.takeRequest()
        assertEquals("/v1/chat/completions", sent.path)
        assertEquals("Bearer sk-1", sent.getHeader("Authorization"))
        val body = JSONObject(sent.body.readUtf8())
        assertEquals("system", body.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertEquals("function", body.getJSONArray("tools").getJSONObject(0).getString("type"))

        assertEquals("Playing BBC One.", (chat.answer(listOf(ToolResult(call.id, "found"))) as AiReply.Done).text)
        val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        val assistantTurn = messages.getJSONObject(2)
        assertFalse(assistantTurn.has("reasoning_content"))
        assertEquals(call.id, assistantTurn.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        assertEquals(call.id, messages.getJSONObject(3).getString("tool_call_id"))
    }

    @Test
    fun aLocalServiceWithoutAKeySendsNoAuthorization() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"content":"hi"}}]}"""))
        OpenAiChat(http, null, "llama", "s", tools, address).ask("hi")
        assertEquals(null, server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun errorsBecomePlainKinds() {
        assertEquals(AiException.Kind.KEY, failure(401, JSONObject("""{"error":{"message":"invalid x-api-key"}}"""), "").kind)
        assertEquals(AiException.Kind.CREDIT, failure(400, JSONObject("""{"error":{"message":"Your credit balance is too low"}}"""), "").kind)
        assertEquals(AiException.Kind.CREDIT, failure(429, null, "slow down").kind)
        // Reports 388-393: a model the free plan doesn't include at all is a model problem (another one is taken).
        assertEquals(AiException.Kind.MODEL, failure(429, JSONObject("""{"error":{"message":"Quota exceeded for metric: x, limit: 0, model: computer-use-preview"}}"""), "").kind)
        assertEquals(AiException.Kind.BUSY, failure(529, JSONObject("""{"error":{"type":"overloaded_error","message":"Overloaded"}}"""), "").kind)
        assertEquals(AiException.Kind.MODEL, failure(404, JSONObject("""{"error":{"message":"model: nope"}}"""), "").kind)
        assertEquals("Overloaded", failure(529, JSONObject("""{"error":{"message":"Overloaded"}}"""), "").detail)
    }

    @Test
    fun modelListsComeFromEachService() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"claude-opus-5-5"},{"id":"claude-haiku-5-5"}]}"""))
        assertEquals(listOf("claude-opus-5-5", "claude-haiku-5-5"), ClaudeChat.models(http, "k", address))
        assertEquals("k", server.takeRequest().getHeader("x-api-key"))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"b-model"},{"id":"a-model"}]}"""))
        assertEquals(listOf("a-model", "b-model"), OpenAiChat.models(http, "k", address))
    }

    @Test
    fun noConnectionIsANetworkProblem() = runBlocking {
        val gone = ClaudeChat(http, "k", "claude-haiku-5-5", "s", tools, "http://127.0.0.1:1/v1")
        try { gone.ask("hi"); fail("reached nothing") } catch (e: AiException) { assertEquals(AiException.Kind.NETWORK, e.kind) }
    }

    @Test
    fun anAddressThatIsNotAWebAddressIsAnErrorNotACrash() {
        // Reports 307, 308, 313: "zee Ma…" or an empty address reached OkHttp, which threw IllegalArgumentException.
        for (bad in listOf("", "zee Marathi", "192.168.1.2:11434/v1")) {
            try {
                runBlocking { OpenAiChat.models(OkHttpClient(), null, bad) }
                fail("no error for '$bad'")
            } catch (e: AiException) {
                assertEquals(AiException.Kind.NETWORK, e.kind)
            }
        }
        try {
            runBlocking { ClaudeChat.models(OkHttpClient(), "k", "api.anthropic.com/v1") }
            fail("no error")
        } catch (e: AiException) {
            assertEquals(AiException.Kind.NETWORK, e.kind)
        }
    }

    @Test
    fun aKeyWithACharacterAHeaderCantCarryIsAKeyErrorNotACrash() {
        // OkHttp refuses such a header value with IllegalArgumentException, before anything is sent.
        for (call in listOf<suspend () -> Unit>(
            { ClaudeChat.models(OkHttpClient(), "sk-\u2018pasted\u2019", "https://example.invalid/v1") },
            { OpenAiChat.models(OkHttpClient(), "sk-line\nbreak", "https://example.invalid/v1") },
        )) {
            try {
                runBlocking { call() }
                fail("no error")
            } catch (e: AiException) {
                assertEquals(AiException.Kind.KEY, e.kind)
            }
        }
    }

    @Test
    fun geminisErrorListGivesItsMessage() {
        // Reports 309, 311: Gemini's OpenAI-compatible API answers errors as a list; the viewer saw "[{".
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(503).setBody("[{\n  \"error\": {\"code\": 503, \"message\": \"This model is currently experiencing high demand.\", \"status\": \"UNAVAILABLE\"}\n}\n]"))
        server.start()
        try {
            runBlocking { OpenAiChat.models(OkHttpClient(), "k", server.url("/v1").toString()) }
            fail("no error")
        } catch (e: AiException) {
            assertEquals(AiException.Kind.BUSY, e.kind)
            assertEquals("This model is currently experiencing high demand.", e.detail)
        } finally {
            server.shutdown()
        }
    }
}

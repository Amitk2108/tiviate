package app.tiviate.data.ai

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** A tool the assistant offers the AI: [schema] is a JSON Schema object for its input. */
internal data class AiTool(val name: String, val description: String, val schema: JSONObject)

internal data class ToolCall(val id: String, val name: String, val input: JSONObject)

internal data class ToolResult(val id: String, val content: String, val error: Boolean = false)

internal sealed interface AiReply {
    /** The AI's answer for the viewer. */
    data class Done(val text: String) : AiReply

    /** The AI wants tools run; [text]: what it said while asking, often empty. */
    data class Tools(val text: String, val calls: List<ToolCall>) : AiReply
}

/** What went wrong, in a way the screen can explain; [detail] is the service's own message. */
class AiException(val kind: Kind, val detail: String) : Exception(detail) {
    enum class Kind { KEY, CREDIT, BUSY, MODEL, NETWORK, REFUSED, OTHER }
}

/**
 * One conversation with an AI service. Each connector keeps the messages in its service's own form, so a
 * conversation can't move between services: the assistant starts a new one when the service or model changes.
 */
internal interface AiChat {
    suspend fun ask(text: String): AiReply

    suspend fun answer(results: List<ToolResult>): AiReply

    /** The conversation so far in the service's own form, to carry on after Tiviate restarts. */
    fun history(): JSONArray
}

private val JSON_TYPE = "application/json".toMediaType()

/** Answers take a while: a model may think before a tool call. */
private fun OkHttpClient.forAi(): OkHttpClient =
    newBuilder().readTimeout(90, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()

private suspend fun post(http: OkHttpClient, request: Request): JSONObject = withContext(Dispatchers.IO) {
    val response = try {
        http.forAi().newCall(request).execute()
    } catch (e: IOException) {
        throw AiException(AiException.Kind.NETWORK, e.message ?: e.javaClass.simpleName)
    }
    response.use { r ->
        val text = r.body?.string().orEmpty()
        // Gemini answers errors as a list, [{"error": {...}}] (reports 309, 311 showed the raw text): its first item.
        val json = runCatching { JSONObject(text) }.getOrNull() ?: runCatching { JSONArray(text).optJSONObject(0) }.getOrNull()
        if (!r.isSuccessful) throw failure(r.code, json, text)
        json ?: throw AiException(AiException.Kind.OTHER, "The service sent something that isn't JSON")
    }
}

private suspend fun get(http: OkHttpClient, request: Request): JSONObject = post(http, request)

/** The service address and a path. A typed address that isn't a web address is an error to show, not a crash (reports 307, 308, 313). */
internal fun aiUrl(address: String, path: String): HttpUrl =
    "${address.trim().trimEnd('/')}/$path".toHttpUrlOrNull()
        ?: throw AiException(AiException.Kind.NETWORK, "Not a web address: ${address.take(60)}")

/** A request to [address]/[path]. OkHttp refuses a header with a character a header can't carry (a key pasted with a curly quote): the key's fault, shown as such. */
internal fun aiRequest(address: String, path: String, build: Request.Builder.() -> Unit): Request {
    val url = aiUrl(address, path)
    return try {
        Request.Builder().url(url).apply(build).build()
    } catch (e: IllegalArgumentException) {
        throw AiException(AiException.Kind.KEY, "The key has a character a key can't have")
    }
}

/** An HTTP error as one of [AiException.Kind], with the service's message ({"error": {"message": …}} on both kinds). */
internal fun failure(code: Int, json: JSONObject?, text: String): AiException {
    val error = json?.opt("error")
    val message = when (error) {
        is JSONObject -> error.optString("message").ifEmpty { error.toString() }
        is String -> error
        else -> json?.optString("message")?.ifEmpty { null } ?: text.take(300)
    }.ifEmpty { "HTTP $code" }
    val lower = message.lowercase()
    val kind = when {
        code == 401 || code == 403 -> AiException.Kind.KEY
        // Reports 388-393: a model the account's plan doesn't include at all ("limit: 0"): another model, not more credit.
        "limit: 0" in lower -> AiException.Kind.MODEL
        code == 402 || "credit" in lower || "balance" in lower || "quota" in lower || "billing" in lower -> AiException.Kind.CREDIT
        code == 404 || (code == 400 && "model" in lower) -> AiException.Kind.MODEL
        code == 429 -> AiException.Kind.CREDIT
        // Report 443: OpenRouter's "Provider returned error" is the model's own server failing: busy, so another try or model.
        code == 529 || code == 503 || code == 502 || code == 500 || "provider returned error" in lower -> AiException.Kind.BUSY
        else -> AiException.Kind.OTHER
    }
    return AiException(kind, message)
}

/** Claude, through Anthropic's Messages API (plain HTTP with the app's OkHttp: the SDK would add several MB to a TV app). */
internal class ClaudeChat(
    private val http: OkHttpClient,
    private val key: String,
    private val model: String,
    private val system: String,
    private val tools: List<AiTool>,
    private val address: String = AiService.CLAUDE.address!!,
    saved: JSONArray? = null,
) : AiChat {
    private val messages = saved ?: JSONArray()

    override fun history(): JSONArray = messages

    override suspend fun ask(text: String): AiReply = send(JSONObject().put("role", "user").put("content", text))

    override suspend fun answer(results: List<ToolResult>): AiReply = send(
        JSONObject().put("role", "user").put(
            "content",
            JSONArray().apply {
                results.forEach { r ->
                    put(JSONObject().put("type", "tool_result").put("tool_use_id", r.id).put("content", r.content).apply { if (r.error) put("is_error", true) })
                }
            },
        ),
    )

    private suspend fun send(message: JSONObject): AiReply {
        messages.put(message)
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 8000)
            .put("system", system)
            // The tools and the system prompt are the same each time: cached, a conversation's later questions cost little.
            .put("cache_control", JSONObject().put("type", "ephemeral"))
            .put("messages", messages)
            .apply { if (tools.isNotEmpty()) put("tools", JSONArray().apply { tools.forEach { put(JSONObject().put("name", it.name).put("description", it.description).put("input_schema", it.schema)) } }) }
        // A TV answer should be quick: little thinking (models that take effort; older ones refuse the field).
        if (EFFORT_MODELS.containsMatchIn(model)) body.put("output_config", JSONObject().put("effort", "low"))
        val fallback = FALLBACK_MODELS.containsMatchIn(model)
        if (fallback) body.put("fallbacks", "default")
        val request = aiRequest(address, "messages") {
            header("x-api-key", key)
            header("anthropic-version", API_VERSION)
            if (fallback) header("anthropic-beta", "server-side-fallback-2026-07-01")
            post(body.toString().toRequestBody(JSON_TYPE))
        }
        val json = post(http, request)
        val content = json.optJSONArray("content") ?: JSONArray()
        // Sent back as it came, thinking blocks included: the next request must carry them unchanged.
        messages.put(JSONObject().put("role", "assistant").put("content", content))
        val blocks = (0 until content.length()).map { content.getJSONObject(it) }
        val text = blocks.filter { it.optString("type") == "text" }.joinToString("\n") { it.optString("text") }.trim()
        val calls = blocks.filter { it.optString("type") == "tool_use" }.map {
            ToolCall(it.getString("id"), it.getString("name"), it.optJSONObject("input") ?: JSONObject())
        }
        return when (json.optString("stop_reason")) {
            "refusal" -> {
                // The refused turn stays out of the conversation, so the next question starts clean.
                messages.remove(messages.length() - 1)
                messages.remove(messages.length() - 1)
                throw AiException(AiException.Kind.REFUSED, text.ifEmpty { "refused" })
            }
            "max_tokens" -> if (calls.isEmpty()) AiReply.Done(text) else throw AiException(AiException.Kind.OTHER, "The answer was cut off")
            else -> if (calls.isNotEmpty()) AiReply.Tools(text, calls) else AiReply.Done(text)
        }
    }

    companion object {
        const val API_VERSION = "2026-10-21"
        private val EFFORT_MODELS = Regex("claude-(opus|sonnet|haiku|fable|mythos)-5|claude-opus-4-[678]|claude-sonnet-4-6")
        private val FALLBACK_MODELS = Regex("claude-(opus-5-5|sonnet-5-5|fable-5-[12])")

        suspend fun models(http: OkHttpClient, key: String, address: String = AiService.CLAUDE.address!!): List<String> {
            val request = aiRequest(address, "models?limit=100") { header("x-api-key", key); header("anthropic-version", API_VERSION); get() }
            val data = get(http, request).optJSONArray("data") ?: JSONArray()
            return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.ifEmpty { null } }
        }
    }
}

/**
 * Every other service: OpenAI's chat format with tools ("function calling"), which OpenAI, Gemini, Grok, DeepSeek,
 * Qwen, Kimi, GLM, MiniMax, Mistral, Groq, OpenRouter and Ollama all answer at their own address.
 */
internal class OpenAiChat(
    private val http: OkHttpClient,
    private val key: String?,
    private val model: String,
    system: String,
    private val tools: List<AiTool>,
    private val address: String,
    saved: JSONArray? = null,
) : AiChat {
    private val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system)).apply {
        saved?.let { for (i in 0 until it.length()) put(it.get(i)) }
    }

    /** Without the system message: it is written again from the app's own words when the chat carries on. */
    override fun history(): JSONArray = JSONArray().apply { for (i in 1 until messages.length()) put(messages.get(i)) }

    private val groq = "groq.com" in address.lowercase()
    private fun schemaFor(schema: JSONObject) = if (groq) nullableOptionals(schema) else schema

    override suspend fun ask(text: String): AiReply {
        messages.put(JSONObject().put("role", "user").put("content", text))
        return send()
    }

    override suspend fun answer(results: List<ToolResult>): AiReply {
        results.forEach { messages.put(JSONObject().put("role", "tool").put("tool_call_id", it.id).put("content", it.content)) }
        return send()
    }

    private suspend fun send(): AiReply {
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .apply {
                if (tools.isNotEmpty()) {
                    put("tools", JSONArray().apply { tools.forEach { put(JSONObject().put("type", "function").put("function", JSONObject().put("name", it.name).put("description", it.description).put("parameters", schemaFor(it.schema)))) } })
                    put("tool_choice", "auto")
                }
            }
        val request = aiRequest(address, "chat/completions") {
            if (!key.isNullOrBlank()) header("Authorization", "Bearer $key")
            // OpenRouter shows the app by these (optional elsewhere, ignored by the others).
            header("X-Title", "Tiviate")
            post(body.toString().toRequestBody(JSON_TYPE))
        }
        val json = post(http, request)
        val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: throw AiException(AiException.Kind.OTHER, "No answer")
        val message = choice.optJSONObject("message") ?: JSONObject()
        val text = message.optString("content").takeIf { !message.isNull("content") }.orEmpty().trim()
        val rawCalls = message.optJSONArray("tool_calls") ?: JSONArray()
        // Some services leave ids out (or empty): the tool answers need one to point at.
        val calls = (0 until rawCalls.length()).mapNotNull { i ->
            val c = rawCalls.optJSONObject(i) ?: return@mapNotNull null
            val f = c.optJSONObject("function") ?: return@mapNotNull null
            val id = c.optString("id").ifEmpty { "call_${messages.length()}_$i" }
            c.put("id", id).put("type", "function")
            val input = runCatching { JSONObject(f.optString("arguments").ifEmpty { "{}" }) }.getOrElse { JSONObject() }
            ToolCall(id, f.optString("name"), input)
        }
        // Kept as the service expects it back: content and tool calls only (DeepSeek refuses its reasoning sent back).
        messages.put(JSONObject().put("role", "assistant").put("content", if (text.isEmpty() && calls.isNotEmpty()) JSONObject.NULL else text).apply { if (rawCalls.length() > 0) put("tool_calls", rawCalls) })
        return when {
            choice.optString("finish_reason") == "content_filter" -> {
                messages.remove(messages.length() - 1)
                throw AiException(AiException.Kind.REFUSED, text.ifEmpty { "refused" })
            }
            calls.isNotEmpty() -> AiReply.Tools(text, calls)
            else -> AiReply.Done(text)
        }
    }

    companion object {
        /**
         * Reports 464, 475: Groq checks each call against the schema, and its models send null for a parameter they leave out
         * ("/channel_id: expected integer, but got null"). For Groq the optional ones also take null; others keep plain types
         * (Gemini's schema takes no list of types).
         */
        internal fun nullableOptionals(schema: JSONObject): JSONObject {
            val copy = JSONObject(schema.toString())
            val required = copy.optJSONArray("required")?.let { r -> (0 until r.length()).map { r.optString(it) }.toSet() }.orEmpty()
            val props = copy.optJSONObject("properties") ?: return copy
            props.keys().forEach { k ->
                val p = props.optJSONObject(k) ?: return@forEach
                val type = p.opt("type")
                if (k !in required && type is String && type != "array" && type != "object") p.put("type", JSONArray().put(type).put("null"))
            }
            return copy
        }

        suspend fun models(http: OkHttpClient, key: String?, address: String): List<String> {
            val request = aiRequest(address, "models") { if (!key.isNullOrBlank()) header("Authorization", "Bearer $key"); get() }
            val data = get(http, request).optJSONArray("data") ?: JSONArray()
            // Gemini names its models "models/…"; the chat request takes the same id it lists.
            return (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.ifEmpty { null } }.sorted()
        }
    }
}

/** A chat with the service the viewer chose in Settings → AI assistant; [AiException] when it isn't set up. */
internal fun newChat(http: OkHttpClient, s: app.tiviate.data.AppSettings, system: String, tools: List<AiTool>, history: JSONArray? = null): AiChat {
    val service = s.aiService
    if (service == AiService.OFF) throw AiException(AiException.Kind.KEY, "No AI service chosen")
    if (service.needsKey && s.aiKey.isNullOrBlank()) throw AiException(AiException.Kind.KEY, "No key")
    val model = s.aiModel ?: service.defaultModel ?: throw AiException(AiException.Kind.MODEL, "No model chosen")
    val address = s.aiAddress?.ifBlank { null } ?: service.address ?: throw AiException(AiException.Kind.OTHER, "No address")
    return if (service.isClaude) ClaudeChat(http, s.aiKey.orEmpty(), model, system, tools, address, history)
    else OpenAiChat(http, s.aiKey, model, system, tools, address, history)
}

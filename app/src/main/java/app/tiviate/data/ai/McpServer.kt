package app.tiviate.data.ai

import app.tiviate.APP_NAME
import app.tiviate.BuildConfig
import app.tiviate.branded
import app.tiviate.data.EventLog
import app.tiviate.data.PhoneLink
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Result of invoking one MCP tool. */
internal data class McpToolResult(val text: String, val isError: Boolean = false)

/** Read-only resource advertised by the MCP server. */
internal data class McpResource(val uri: String, val name: String, val description: String, val mimeType: String = "application/json")

/**
 * Local-network MCP server (Streamable HTTP, JSON-RPC 2.0, GitHub #140): off by default, only runs while switched on
 * in Settings → AI assistant and only when a fixed code (6+ digits) is set.
 *
 * Authentication uses the viewer's fixed code (`Authorization: Bearer <code>` or `X-Tiviate-Code: <code>`) with the
 * same exponential wrong-code lockout as [PhoneLink] (5 wrong attempts → 30 s, doubling up to 1 hour). Neither the
 * code nor tool credentials are ever logged.
 */
class McpServer internal constructor(
    /** Supplies the fixed code (6+ digits); null or too short refuses every request. */
    private val codeProvider: () -> String?,
    private val tools: () -> List<AiTool>,
    private val callTool: suspend (name: String, arguments: JSONObject) -> McpToolResult,
    private val resources: () -> List<McpResource> = { emptyList() },
    private val readResource: (suspend (uri: String) -> String?)? = null,
    private val mcpEnabled: () -> Boolean = { true },
    private val restEnabled: () -> Boolean = { false },
    private val serverVersion: String = BuildConfig.VERSION_NAME,
    private val instructions: String = DEFAULT_INSTRUCTIONS,
    /** Monotonic clock in milliseconds; tests pass their own. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    @Volatile var port: Int = 0
        private set
    @Volatile private var server: ServerSocket? = null

    private val lifecycleLock = Any()
    private val inFlight = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val guard = Any()
    private var wrong = 0
    private var locks = 0
    private var lockedUntil: Long? = null

    val isRunning: Boolean get() = server?.let { !it.isClosed } == true

    /** Starts listening on the first free port in [ports]; false when none is free or no valid fixed code is set. */
    fun start(ports: IntRange = DEFAULT_PORT..(DEFAULT_PORT + PORT_SPAN)): Boolean = synchronized(lifecycleLock) {
        if (server != null) return@synchronized true
        if (!hasValidCode()) return@synchronized false
        val ss = ports.firstNotNullOfOrNull { p -> runCatching { ServerSocket(p) }.getOrNull() } ?: return@synchronized false
        server = ss
        port = ss.localPort
        thread(name = "tiviate-mcp", isDaemon = true) {
            while (!ss.isClosed) {
                val socket = runCatching { ss.accept() }.getOrNull() ?: break
                if (!inFlight.tryAcquire()) {
                    runCatching {
                        socket.use { s ->
                            s.soTimeout = 2_000
                            respond(s.getOutputStream(), 503, JSON, """{"ok":false,"error":"Server busy"}""")
                        }
                    }
                    continue
                }
                thread(name = "tiviate-mcp-req", isDaemon = true) {
                    try {
                        runCatching { socket.use { handle(it) } }
                    } finally {
                        inFlight.release()
                    }
                }
            }
        }
        true
    }

    fun stop() = synchronized(lifecycleLock) {
        runCatching { server?.close() }
        server = null
        port = 0
    }

    /** "http://192.168.1.9:8787", or null when not running or not on a network. */
    fun baseUrl(): String? = if (!isRunning) null else PhoneLink.localAddress()?.let { "http://$it:$port" }

    /** "http://192.168.1.9:8787/mcp", or null when not running or not on a network. */
    fun address(): String? = baseUrl()?.let { "$it$PATH" }

    /** "http://192.168.1.9:8787/skill.md", or null when not running or not on a network. */
    fun skillAddress(): String? = baseUrl()?.let { "$it$SKILL_PATH" }

    /** "http://192.168.1.9:8787/api/tools", or null when not running or not on a network. */
    fun restAddress(): String? = baseUrl()?.let { "$it$REST_TOOLS_PATH" }

    private fun hasValidCode(): Boolean = codeProvider()?.let { it.length >= PhoneLink.MIN_FIXED_CODE } == true

    private fun handle(socket: Socket) {
        socket.soTimeout = SOCKET_TIMEOUT_MS
        val out = socket.getOutputStream()
        if (!isLocalAddress(socket.inetAddress)) {
            respond(out, 403, JSON, """{"error":"Local network only"}""")
            return
        }
        val input = BufferedInputStream(socket.getInputStream())
        val requestLine = readLine(input)?.split(' ') ?: return
        val method = requestLine.getOrNull(0).orEmpty()
        val path = requestLine.getOrNull(1).orEmpty().substringBefore('?')
        val headers = LinkedHashMap<String, String>()
        var headerCount = 0
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            if (++headerCount > MAX_HEADERS) {
                respond(out, 400, JSON, """{"error":"Too many headers"}""")
                return
            }
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }

        // DNS-rebinding defence (MCP Streamable HTTP spec): reject non-local browser Origin headers.
        val origin = headers["origin"]
        if (origin != null && !isLocalOrigin(origin)) {
            respond(out, 403, JSON, """{"error":"Forbidden origin"}""")
            return
        }

        // Public skill & OpenAPI documents (no credentials, PIN, or user data) — mirrors PhoneLink's GET /.
        if (path == SKILL_PATH || path == "/SKILL.md" || path == OPENAPI_PATH) {
            if (!restEnabled()) {
                respond(out, 404, "text/plain; charset=utf-8", "Not found")
                return
            }
            if (method != "GET") {
                respond(out, 405, JSON, """{"error":"Method not allowed"}""", extraHeaders = mapOf("Allow" to "GET"))
                return
            }
            val host = headers["host"]?.takeIf { isSafeHostHeader(it) }?.let { "http://$it" }
                ?: baseUrl()
                ?: "http://127.0.0.1:$port"
            if (path == OPENAPI_PATH) {
                val spec = McpOpenApi.render(host, tools(), resources(), includeMcp = mcpEnabled(), appVersion = serverVersion)
                respond(out, 200, JSON, spec)
                return
            }
            val doc = McpSkill.render(host, tools())
            respond(
                out,
                200,
                "text/markdown; charset=utf-8",
                doc,
                extraHeaders = mapOf("Content-Disposition" to """inline; filename="SKILL.md""""),
            )
            return
        }

        val isMcpPath = path == PATH
        val isRestPath = path == REST_TOOLS_PATH ||
            path.startsWith("$REST_TOOLS_PATH/") ||
            path == REST_RESOURCES_PATH ||
            path.startsWith("$REST_RESOURCES_PATH/")

        if (isMcpPath && !mcpEnabled()) {
            respond(out, 404, "text/plain; charset=utf-8", "Not found")
            return
        }
        if (isRestPath && !restEnabled()) {
            respond(out, 404, "text/plain; charset=utf-8", "Not found")
            return
        }
        if (!isMcpPath && !isRestPath) {
            respond(out, 404, "text/plain; charset=utf-8", "Not found")
            return
        }

        if (isMcpPath) {
            if (method == "GET") {
                respond(out, 405, JSON, """{"error":"Method not allowed"}""", extraHeaders = mapOf("Allow" to "POST, DELETE"))
                return
            }
            if (method != "POST" && method != "DELETE") {
                respond(out, 405, JSON, """{"error":"Method not allowed"}""", extraHeaders = mapOf("Allow" to "POST, DELETE"))
                return
            }
        }

        val rawLength = headers["content-length"]
        val parsedLength = rawLength?.toLongOrNull()
        val drainLength = (parsedLength ?: 0L).coerceIn(0L, 65_536L).toInt()
        val chunked = headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true

        // Lockout check before reading up to 40 MiB of body.
        lockLeft().takeIf { it > 0 }?.let {
            tooMany(socket, input, out, it, drainLength)
            return
        }

        val token = extractToken(headers)
        if (token == null) {
            respond(out, 401, JSON, """{"error":"Unauthorized"}""", extraHeaders = mapOf("WWW-Authenticate" to """Bearer realm="Tiviate MCP""""))
            return
        }

        val waitMs = checkCode(token)
        if (waitMs > 0) {
            tooMany(socket, input, out, waitMs, drainLength)
            return
        }
        if (waitMs < 0) {
            respond(out, 401, JSON, """{"error":"Unauthorized"}""", extraHeaders = mapOf("WWW-Authenticate" to """Bearer realm="Tiviate MCP""""))
            return
        }

        if (!chunked && rawLength != null) {
            if (parsedLength == null || parsedLength < 0L) {
                respond(out, 400, JSON, """{"ok":false,"error":"Invalid Content-Length"}""")
                return
            }
            if (parsedLength > MAX_BODY.toLong()) {
                respond(out, 413, JSON, """{"ok":false,"error":"Payload too large"}""")
                return
            }
        }
        val length = (parsedLength ?: 0L).toInt()

        if (isRestPath) {
            handleRest(method, path, input, out, length, chunked)
            return
        }

        if (method == "DELETE") {
            respond(out, 200, JSON, """{"ok":true}""")
            return
        }

        val bodyBytes = readBody(input, length, chunked)
        if (bodyBytes == null) {
            respond(out, 413, JSON, """{"ok":false,"error":"Payload too large"}""")
            return
        }

        val bodyText = String(bodyBytes, Charsets.UTF_8).trim()
        if (bodyText.isEmpty()) {
            respond(out, 400, JSON, rpcError(JSONObject.NULL, -32700, "Empty request body").toString())
            return
        }

        val sessionId = headers["mcp-session-id"]?.ifBlank { null }
        val parsed = runCatching {
            if (bodyText.startsWith('[')) JSONArray(bodyText) else JSONObject(bodyText)
        }.getOrNull()

        if (parsed == null) {
            respond(out, 400, JSON, rpcError(JSONObject.NULL, -32700, "Parse error").toString())
            return
        }

        when (parsed) {
            is JSONObject -> {
                val reply = dispatchSingle(parsed)
                if (reply == null) {
                    respond(out, 202, JSON, "")
                } else {
                    val extra = if (parsed.optString("method") == "initialize") {
                        mapOf("Mcp-Session-Id" to (sessionId ?: UUID.randomUUID().toString()))
                    } else {
                        emptyMap()
                    }
                    respond(out, 200, JSON, reply.toString(), extraHeaders = extra)
                }
            }
            is JSONArray -> {
                if (parsed.length() == 0) {
                    respond(out, 400, JSON, rpcError(JSONObject.NULL, -32600, "Empty batch").toString())
                    return
                }
                val replies = JSONArray()
                var initHeader = false
                for (i in 0 until parsed.length()) {
                    val item = parsed.optJSONObject(i)
                    if (item == null) {
                        replies.put(rpcError(JSONObject.NULL, -32600, "Invalid Request"))
                    } else {
                        if (item.optString("method") == "initialize") initHeader = true
                        dispatchSingle(item)?.let { replies.put(it) }
                    }
                }
                if (replies.length() == 0) {
                    respond(out, 202, JSON, "")
                } else {
                    val extra = if (initHeader) mapOf("Mcp-Session-Id" to (sessionId ?: UUID.randomUUID().toString())) else emptyMap()
                    respond(out, 200, JSON, replies.toString(), extraHeaders = extra)
                }
            }
        }
    }

    /** REST API for Skill consumers: GET /api/tools, POST /api/tools/{name}, GET /api/resources[/{name}]. */
    private fun handleRest(
        method: String,
        path: String,
        input: InputStream,
        out: OutputStream,
        length: Int,
        chunked: Boolean,
    ) {
        when {
            path == REST_TOOLS_PATH -> {
                if (method != "GET") {
                    respond(out, 405, JSON, """{"ok":false,"error":"Method not allowed"}""", extraHeaders = mapOf("Allow" to "GET"))
                    return
                }
                val arr = JSONArray()
                tools().forEach { t ->
                    arr.put(
                        JSONObject()
                            .put("name", t.name)
                            .put("description", t.description)
                            .put("parameters", t.schema),
                    )
                }
                respond(out, 200, JSON, JSONObject().put("ok", true).put("count", arr.length()).put("tools", arr).toString())
            }
            path.startsWith("$REST_TOOLS_PATH/") -> {
                if (method != "POST") {
                    respond(out, 405, JSON, """{"ok":false,"error":"Method not allowed"}""", extraHeaders = mapOf("Allow" to "POST"))
                    return
                }
                val name = path.removePrefix("$REST_TOOLS_PATH/").trim('/')
                if (name.isEmpty() || '/' in name || tools().none { it.name == name }) {
                    respond(out, 404, JSON, JSONObject().put("ok", false).put("tool", name).put("error", "Unknown tool: $name").toString())
                    return
                }
                val bodyBytes = readBody(input, length, chunked)
                if (bodyBytes == null) {
                    respond(out, 413, JSON, """{"ok":false,"error":"Payload too large"}""")
                    return
                }
                val raw = String(bodyBytes, Charsets.UTF_8).trim()
                val args = if (raw.isEmpty()) {
                    JSONObject()
                } else {
                    runCatching { JSONObject(raw) }.getOrNull() ?: run {
                        respond(out, 400, JSON, """{"ok":false,"error":"Request body must be a JSON object"}""")
                        return
                    }
                }
                val result = runCatching { runBlocking { callTool(name, args) } }.getOrElse { e ->
                    EventLog.note("REST", "$name failed: ${e.javaClass.simpleName}")
                    val detail = Assistant.withoutServers(e.message ?: e.javaClass.simpleName)
                    McpToolResult("Failed: $detail", isError = true)
                }
                val payload = JSONObject().put("ok", !result.isError).put("tool", name)
                if (result.isError) {
                    payload.put("error", result.text)
                    respond(out, 400, JSON, payload.toString())
                } else {
                    payload.put("result", parseJsonOrString(result.text))
                    respond(out, 200, JSON, payload.toString())
                }
            }
            path == REST_RESOURCES_PATH -> {
                if (method != "GET") {
                    respond(out, 405, JSON, """{"ok":false,"error":"Method not allowed"}""", extraHeaders = mapOf("Allow" to "GET"))
                    return
                }
                val arr = JSONArray()
                resources().forEach { r ->
                    arr.put(
                        JSONObject()
                            .put("name", r.uri.substringAfter("://"))
                            .put("uri", r.uri)
                            .put("title", r.name)
                            .put("description", r.description)
                            .put("mimeType", r.mimeType),
                    )
                }
                respond(out, 200, JSON, JSONObject().put("ok", true).put("resources", arr).toString())
            }
            path.startsWith("$REST_RESOURCES_PATH/") -> {
                if (method != "GET") {
                    respond(out, 405, JSON, """{"ok":false,"error":"Method not allowed"}""", extraHeaders = mapOf("Allow" to "GET"))
                    return
                }
                val key = path.removePrefix("$REST_RESOURCES_PATH/").trim('/')
                val res = resources().firstOrNull { it.uri == key || it.uri.substringAfter("://") == key }
                if (res == null) {
                    respond(out, 404, JSON, JSONObject().put("ok", false).put("error", "Resource not found: $key").toString())
                    return
                }
                val text = runCatching { runBlocking { readResource?.invoke(res.uri) } }.getOrNull()
                if (text == null) {
                    respond(out, 404, JSON, JSONObject().put("ok", false).put("error", "Resource unavailable: $key").toString())
                    return
                }
                respond(out, 200, res.mimeType + "; charset=utf-8", text)
            }
            else -> respond(out, 404, JSON, """{"ok":false,"error":"Not found"}""")
        }
    }

    private fun parseJsonOrString(text: String): Any {
        val trimmed = text.trim()
        if (trimmed.startsWith('{')) runCatching { return JSONObject(trimmed) }
        if (trimmed.startsWith('[')) runCatching { return JSONArray(trimmed) }
        return text
    }

    /** Dispatches one JSON-RPC 2.0 message; returns null for notifications (no "id"). */
    private fun dispatchSingle(req: JSONObject): JSONObject? {
        val hasId = req.has("id") && !req.isNull("id")
        val id: Any = if (hasId) req.get("id") else JSONObject.NULL
        val method = req.optString("method")
        if (method.isEmpty()) {
            return if (hasId) rpcError(id, -32600, "Invalid Request: missing method") else null
        }

        // Notifications (no id) never return a JSON-RPC payload.
        if (!hasId) return null

        val params = req.optJSONObject("params") ?: JSONObject()
        return when (method) {
            "initialize" -> {
                val requested = params.optString("protocolVersion")
                val negotiated = if (requested in SUPPORTED_VERSIONS) requested else PROTOCOL_VERSION
                val caps = JSONObject()
                    .put("tools", JSONObject().put("listChanged", false))
                if (resources().isNotEmpty()) {
                    caps.put("resources", JSONObject().put("subscribe", false).put("listChanged", false))
                }
                rpcResult(
                    id,
                    JSONObject()
                        .put("protocolVersion", negotiated)
                        .put("capabilities", caps)
                        .put("serverInfo", JSONObject().put("name", APP_NAME.lowercase()).put("version", serverVersion))
                        .put("instructions", branded(instructions)),
                )
            }
            "ping" -> rpcResult(id, JSONObject())
            "tools/list" -> {
                val arr = JSONArray()
                tools().forEach { t ->
                    arr.put(
                        JSONObject()
                            .put("name", t.name)
                            .put("description", t.description)
                            .put("inputSchema", t.schema),
                    )
                }
                rpcResult(id, JSONObject().put("tools", arr))
            }
            "tools/call" -> {
                val name = params.optString("name")
                if (name.isEmpty()) return rpcError(id, -32602, "Missing tool name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val result = runCatching { runBlocking { callTool(name, args) } }.getOrElse { e ->
                    EventLog.note("MCP", "$name failed: ${e.javaClass.simpleName}")
                    val detail = Assistant.withoutServers(e.message ?: e.javaClass.simpleName)
                    McpToolResult("Failed: $detail", isError = true)
                }
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", result.text))
                rpcResult(id, JSONObject().put("content", content).put("isError", result.isError))
            }
            "resources/list" -> {
                val arr = JSONArray()
                resources().forEach { r ->
                    arr.put(
                        JSONObject()
                            .put("uri", r.uri)
                            .put("name", r.name)
                            .put("description", r.description)
                            .put("mimeType", r.mimeType),
                    )
                }
                rpcResult(id, JSONObject().put("resources", arr))
            }
            "resources/read" -> {
                val uri = params.optString("uri")
                if (uri.isEmpty()) return rpcError(id, -32602, "Missing resource uri")
                val res = resources().firstOrNull { it.uri == uri } ?: return rpcError(id, -32002, "Resource not found: $uri")
                val text = runCatching { runBlocking { readResource?.invoke(uri) } }.getOrNull()
                    ?: return rpcError(id, -32002, "Resource unavailable: $uri")
                val contents = JSONArray().put(
                    JSONObject()
                        .put("uri", res.uri)
                        .put("mimeType", res.mimeType)
                        .put("text", text),
                )
                rpcResult(id, JSONObject().put("contents", contents))
            }
            "prompts/list" -> rpcResult(id, JSONObject().put("prompts", JSONArray()))
            else -> rpcError(id, -32601, "Method not found: $method")
        }
    }

    private fun rpcResult(id: Any, result: JSONObject): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)

    private fun rpcError(id: Any, code: Int, message: String): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("error", JSONObject().put("code", code).put("message", message))

    /**
     * Same exponential lockout as [PhoneLink]: 0 for the right code, -1 for a wrong one, or ms remaining while locked.
     * Never rotates the viewer's fixed code.
     */
    private fun checkCode(given: String): Long = synchronized(guard) {
        val now = clock()
        lockedUntil?.let { if (now < it) return it - now }
        val expected = codeProvider()?.takeIf { it.length >= PhoneLink.MIN_FIXED_CODE } ?: return -1
        if (MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))) return 0
        if (++wrong >= MAX_WRONG) {
            wrong = 0
            lockedUntil = now + (FIRST_LOCK_MS shl locks.coerceAtMost(20)).coerceAtMost(MAX_LOCK_MS)
            locks++
        }
        -1
    }

    private fun lockLeft(): Long = synchronized(guard) { lockedUntil?.let { (it - clock()).coerceAtLeast(0) } ?: 0 }

    private fun extractToken(headers: Map<String, String>): String? {
        val auth = headers["authorization"]
        if (auth != null && auth.length > 7 && auth.substring(0, 7).equals("Bearer ", ignoreCase = true)) {
            return auth.substring(7).trim().ifEmpty { null }
        }
        return headers["x-tiviate-code"]?.trim()?.ifEmpty { null }
    }

    private fun readBody(input: InputStream, contentLength: Int, chunked: Boolean): ByteArray? {
        if (!chunked) {
            if (contentLength !in 0..MAX_BODY) return null
            val body = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(body, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            return if (read == contentLength) body else body.copyOf(read)
        }
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input)?.substringBefore(';')?.trim() ?: break
            val sizeLong = sizeLine.toLongOrNull(16) ?: return null
            if (sizeLong == 0L) {
                // Consume trailing headers until blank line.
                while (true) {
                    val trailer = readLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            val remainingAllowed = (MAX_BODY - out.size()).toLong()
            if (sizeLong < 0L || sizeLong > remainingAllowed) return null
            val size = sizeLong.toInt()
            var left = size
            val buf = ByteArray(minOf(size, 8_192))
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size, left))
                if (n < 0) return null
                out.write(buf, 0, n)
                left -= n
            }
            readLine(input) // CRLF after chunk
        }
        return out.toByteArray()
    }

    private fun tooMany(socket: Socket, input: InputStream, out: OutputStream, waitMs: Long, length: Int) {
        val waitSec = (waitMs + 999) / 1000
        respond(
            out,
            429,
            JSON,
            """{"ok":false,"wait":$waitSec}""",
            extraHeaders = mapOf("Retry-After" to waitSec.toString()),
        )
        runCatching {
            socket.shutdownOutput()
            socket.soTimeout = 1_000
            val buf = ByteArray(8_192)
            var left = length.coerceIn(0, 65_536)
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size, left))
                if (n < 0) break
                left -= n
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8_192) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return null
    }

    private fun respond(
        out: OutputStream,
        status: Int,
        type: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            202 -> "Accepted"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val headerBlock = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            if (bytes.isNotEmpty()) append("Content-Type: ").append(type).append("\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("Connection: close\r\n\r\n")
        }
        out.write(headerBlock.toByteArray(Charsets.US_ASCII))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    companion object {
        const val PATH = "/mcp"
        const val SKILL_PATH = "/skill.md"
        const val OPENAPI_PATH = "/openapi.json"
        const val REST_TOOLS_PATH = "/api/tools"
        const val REST_RESOURCES_PATH = "/api/resources"
        /** Outside PhoneLink's 8765–8775 range so both can run side by side. */
        const val DEFAULT_PORT = 8787
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
        private const val PORT_SPAN = 10
        private const val SOCKET_TIMEOUT_MS = 60_000
        private const val JSON = "application/json; charset=utf-8"
        private const val MAX_BODY = 40 * 1024 * 1024
        private const val MAX_HEADERS = 128
        private const val MAX_CONCURRENT_REQUESTS = 32
        private const val MAX_WRONG = 5
        private const val FIRST_LOCK_MS = 30_000L
        private const val MAX_LOCK_MS = 3_600_000L
        private val SAFE_HOST = Regex("^[A-Za-z0-9._:\\[\\]-]+$")

        const val PROTOCOL_VERSION = "2025-03-26"
        private val SUPPORTED_VERSIONS = setOf("2025-06-18", "2025-03-26", "2024-11-05")

        private const val DEFAULT_INSTRUCTIONS =
            "Tiviate IPTV player running on the local network. Use list_settings to discover setting ids before calling change_setting or setting_details. " +
                "Use search, groups, or list_all_groups to find channel_id values before playing, favouriting, organising, or recording. " +
                "restore_backup and sync_put show a confirmation dialog on the TV screen before replacing the setup. Never print passwords, keys or the PIN."

        internal fun isSafeHostHeader(host: String): Boolean =
            host.isNotBlank() && host.length <= 255 && SAFE_HOST.matches(host)

        /** Accepts loopback, RFC 1918 private LAN, link-local, RFC 6598 CGNAT (Tailscale), and IPv6 ULA peers only. */
        internal fun isLocalAddress(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
            return when (addr) {
                is Inet4Address -> isLocalIpv4(addr.address)
                is Inet6Address -> {
                    val b = addr.address
                    // IPv6 ULA fc00::/7
                    if ((b[0].toInt() and 0xFE) == 0xFC) return true
                    // IPv4-mapped IPv6 ::ffff:a.b.c.d
                    val mapped = (0 until 10).all { b[it].toInt() == 0 } &&
                        (b[10].toInt() and 0xFF) == 0xFF &&
                        (b[11].toInt() and 0xFF) == 0xFF
                    if (mapped) isLocalIpv4(b.copyOfRange(12, 16)) else false
                }
                else -> false
            }
        }

        private fun isLocalIpv4(b: ByteArray): Boolean {
            if (b.size != 4) return false
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            return when {
                b0 == 10 -> true
                b0 == 127 -> true
                b0 == 192 && b1 == 168 -> true
                b0 == 172 && b1 in 16..31 -> true
                b0 == 100 && b1 in 64..127 -> true // Tailscale / RFC 6598 CGNAT
                b0 == 169 && b1 == 254 -> true
                else -> false
            }
        }

        /** Accepts localhost, private/LAN IPv4, link-local, or local mDNS/home.arpa origins to block DNS rebinding. */
        internal fun isLocalOrigin(origin: String): Boolean {
            val host = runCatching { URI(origin).host?.lowercase()?.trim('[', ']') }.getOrNull() ?: return false
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host.endsWith(".local") || host.endsWith(".home.arpa")) return true
            val parts = host.split('.')
            if (parts.size == 4) {
                val nums = parts.map { it.toIntOrNull() ?: return false }
                if (nums.any { it !in 0..255 }) return false
                return isLocalIpv4(byteArrayOf(nums[0].toByte(), nums[1].toByte(), nums[2].toByte(), nums[3].toByte()))
            }
            if (':' in host && host.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) {
                return host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")
            }
            return false
        }
    }
}

package app.tiviate.data.ai

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.tiviate.TiviateApp
import app.tiviate.data.AppSettings
import app.tiviate.data.PhoneLink
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class McpServerTest {
    private val http = OkHttpClient()
    private val jsonType = "application/json".toMediaType()
    private val now = AtomicLong(10_000L)
    private val code = AtomicReference<String?>("123456")
    private val loopback: InetAddress = InetAddress.getLoopbackAddress()
    private val sampleTools = listOf(
        Assistant.tool("echo", "Echo back text", "text" to "string:Text to echo"),
    )
    private val sampleResources = listOf(
        McpResource("tiviate://test", "Test", "Test resource"),
    )
    private var server: McpServer? = null

    @After
    fun tearDown() {
        server?.stop()
    }

    private fun startServer(
        fixedCode: String? = "123456",
        mcpEnabled: Boolean = true,
        restEnabled: Boolean = false,
        lockout: PhoneLink.FixedCodeLockout = PhoneLink.FixedCodeLockout { now.get() },
        headerDeadlineMs: Long = 10_000L,
        requestDeadlineMs: Long = 30_000L,
    ): McpServer {
        code.set(fixedCode)
        val s = McpServer(
            codeProvider = { code.get() },
            tools = { sampleTools },
            callTool = { name, args ->
                when (name) {
                    "echo" -> McpToolResult("echo:${args.optString("text")}")
                    else -> McpToolResult("Unknown tool: $name", isError = true)
                }
            },
            resources = { sampleResources },
            readResource = { uri -> if (uri == "tiviate://test") """{"ok":true}""" else null },
            mcpEnabled = { mcpEnabled },
            restEnabled = { restEnabled },
            serverVersion = "0.9.27",
            clock = { now.get() },
            lockout = lockout,
            headerDeadlineMs = headerDeadlineMs,
            requestDeadlineMs = requestDeadlineMs,
        )
        server = s
        return s
    }

    private fun post(
        s: McpServer,
        body: String,
        token: String? = "123456",
        path: String = McpServer.PATH,
        origin: String? = null,
        useCustomHeader: Boolean = false,
    ): Pair<Int, String> {
        val req = Request.Builder()
            .url("http://127.0.0.1:${s.port}$path")
            .post(body.toRequestBody(jsonType))
            .apply {
                if (token != null) {
                    if (useCustomHeader) header("X-Tiviate-Code", token)
                    else header("Authorization", "Bearer $token")
                }
                if (origin != null) header("Origin", origin)
            }
            .build()
        return http.newCall(req).execute().use { it.code to it.body.string() }
    }

    @Test
    fun refusesToStartWithoutValidFixedCodeOrBindAddress() {
        assertFalse(startServer(null).start(0..0, bindAddress = loopback))
        assertFalse(startServer("1234").start(0..0, bindAddress = loopback))
        assertFalse(startServer("123456").start(0..0, bindAddress = null))
        assertTrue(startServer("123456").start(0..0, bindAddress = loopback))
    }

    @Test
    fun requiresValidBearerOrCodeHeaderAndEnforcesLockout() {
        val s = startServer("654321")
        assertTrue(s.start(0..0, bindAddress = loopback))

        // Missing auth -> 401
        assertEquals(401, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = null).first)

        // 5 wrong attempts -> 401 each, 6th (even with right code) -> 429 with wait=30
        repeat(5) {
            assertEquals(401, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = "000000").first)
        }
        val (lockedStatus, lockedBody) = post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = "654321")
        assertEquals(429, lockedStatus)
        assertTrue(lockedBody, "\"wait\":30" in lockedBody)
        assertEquals("fixed code is never rotated", "654321", code.get())

        // Still locked before 30 s
        now.addAndGet(29_000L)
        assertEquals(429, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = "654321").first)

        // Repeated wrong tries without a valid login in between escalate to 60 s
        now.addAndGet(1_000L)
        repeat(5) {
            assertEquals(401, post(s, """{"jsonrpc":"2.0","id":2,"method":"ping"}""", token = "111111").first)
        }
        val (secondLockStatus, secondLockBody) = post(s, """{"jsonrpc":"2.0","id":2,"method":"ping"}""", token = "654321")
        assertEquals(429, secondLockStatus)
        assertTrue(secondLockBody, "\"wait\":60" in secondLockBody)

        // Once unlocked, a valid login (Bearer or X-Tiviate-Code) succeeds
        now.addAndGet(60_000L)
        assertEquals(200, post(s, """{"jsonrpc":"2.0","id":3,"method":"ping"}""", token = "654321").first)
        assertEquals(200, post(s, """{"jsonrpc":"2.0","id":4,"method":"ping"}""", token = "654321", useCustomHeader = true).first)

        // ...but doesn't wipe the count: a guesser can't slip 4 tries between an AI app's requests forever
        repeat(4) {
            assertEquals(401, post(s, """{"jsonrpc":"2.0","id":5,"method":"ping"}""", token = "222222").first)
        }
        assertEquals(200, post(s, """{"jsonrpc":"2.0","id":6,"method":"ping"}""", token = "654321").first)
        assertEquals(401, post(s, """{"jsonrpc":"2.0","id":7,"method":"ping"}""", token = "333333").first)
        val (thirdLockStatus, thirdLockBody) = post(s, """{"jsonrpc":"2.0","id":8,"method":"ping"}""", token = "654321")
        assertEquals(429, thirdLockStatus)
        assertTrue(thirdLockBody, "\"wait\":120" in thirdLockBody)

        // Six quiet hours later a typo starts from the first, short lock again.
        now.addAndGet(6 * 3_600_000L + 120_000L)
        repeat(5) { assertEquals(401, post(s, """{"jsonrpc":"2.0","id":9,"method":"ping"}""", token = "444444").first) }
        assertTrue("\"wait\":30" in post(s, """{"jsonrpc":"2.0","id":10,"method":"ping"}""", token = "654321").second)
    }

    @Test
    fun sharesFixedCodeLockoutWithPhoneLink() {
        val shared = PhoneLink.FixedCodeLockout { now.get() }
        val mcp = startServer("123456", lockout = shared)
        assertTrue(mcp.start(0..0, bindAddress = loopback))
        val phone = PhoneLink(PhoneLink.Form.PLAYLIST, fixedCode = "123456", clock = { now.get() }, fixedLockout = shared) {}
        assertTrue(phone.start(0..0))
        try {
            fun phonePost(givenCode: String): Int = http.newCall(
                Request.Builder().url("http://127.0.0.1:${phone.port}/send")
                    .post(FormBody.Builder().add("code", givenCode).build()).build(),
            ).execute().use { it.code }

            // 3 wrong guesses on PhoneLink + 2 wrong guesses on MCP = 5 total -> locks BOTH!
            repeat(3) { assertEquals(403, phonePost("000000")) }
            repeat(2) { assertEquals(401, post(mcp, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = "999999").first) }

            assertEquals("MCP is locked", 429, post(mcp, """{"jsonrpc":"2.0","id":2,"method":"ping"}""", token = "123456").first)
            assertEquals("PhoneLink is locked too", 429, phonePost("123456"))
        } finally {
            phone.stop()
        }
    }

    @Test
    fun concurrentWrongGuessesStillAllowOnlyFiveTries() {
        val s = startServer("123456")
        assertTrue(s.start(0..0, bindAddress = loopback))
        val pool = Executors.newFixedThreadPool(8)
        try {
            val codes = (1..12).map {
                pool.submit<Int> { post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = "999999").first }
            }.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(5, codes.count { it == 401 })
            assertEquals(7, codes.count { it == 429 })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun lockedServerAnswersBeforeReadingHugeBody() {
        val s = startServer("123456")
        assertTrue(s.start(0..0, bindAddress = loopback))
        repeat(5) { assertEquals(401, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = "000000").first) }
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            val started = System.nanoTime()
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer 123456\r\nContent-Length: 40000000\r\n\r\n".toByteArray())
                flush()
            }
            val status = sock.getInputStream().bufferedReader().readLine()
            assertEquals("HTTP/1.1 429 Too Many Requests", status)
            assertTrue(System.nanoTime() - started < 3_000_000_000L)
        }
    }

    @Test
    fun rejectsDisallowedHostHeadersBeforeLockoutAndAllowsLocalHosts() {
        val s = startServer("123456")
        assertTrue(s.start(0..0, bindAddress = loopback))

        // Web page on evil.example trying wrong codes must get 403 and NEVER lock out the real user
        repeat(10) {
            Socket("127.0.0.1", s.port).use { sock ->
                sock.soTimeout = 5_000
                sock.getOutputStream().apply {
                    write("POST /mcp HTTP/1.1\r\nHost: evil.example\r\nAuthorization: Bearer 000000\r\nContent-Length: 2\r\n\r\n{}".toByteArray())
                    flush()
                }
                val status = sock.getInputStream().bufferedReader().readLine()
                assertEquals("HTTP/1.1 403 Forbidden", status)
            }
        }
        // Missing Host header -> 403
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nAuthorization: Bearer 123456\r\nContent-Length: 2\r\n\r\n{}".toByteArray())
                flush()
            }
            assertEquals("HTTP/1.1 403 Forbidden", sock.getInputStream().bufferedReader().readLine())
        }
        // Real user with valid Host (IP literal or *.home.arpa) is NOT locked out!
        assertEquals(200, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", token = "123456").first)
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            val payload = """{"jsonrpc":"2.0","id":2,"method":"ping"}"""
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nHost: tv.home.arpa:8787\r\nAuthorization: Bearer 123456\r\nContent-Length: ${payload.length}\r\n\r\n$payload".toByteArray())
                flush()
            }
            assertEquals("HTTP/1.1 200 OK", sock.getInputStream().bufferedReader().readLine())
        }
    }

    @Test
    fun blocksNonLocalOriginHeaderAndAllowsLocalOrigins() {
        val s = startServer("123456")
        assertTrue(s.start(0..0, bindAddress = loopback))
        assertEquals(403, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", origin = "https://evil.example").first)
        assertEquals(200, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", origin = "http://localhost:3000").first)
        assertEquals(200, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""", origin = "http://192.168.15.10").first)
        assertTrue(McpServer.isLocalOrigin("http://tiviate.home.arpa"))
        assertFalse(McpServer.isLocalOrigin("https://attacker.com"))
    }

    @Test
    fun handlesFullMcpJsonRpcLifecycle() {
        val s = startServer("123456")
        assertTrue(s.start(0..0, bindAddress = loopback))

        // GET /mcp -> 405, unknown path -> 404
        http.newCall(Request.Builder().url("http://127.0.0.1:${s.port}/mcp").get().build()).execute().use {
            assertEquals(405, it.code)
        }
        assertEquals(404, post(s, "{}", path = "/other").first)

        // initialize returns capabilities and Mcp-Session-Id
        val initReq = Request.Builder()
            .url("http://127.0.0.1:${s.port}/mcp")
            .header("Authorization", "Bearer 123456")
            .post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""".toRequestBody(jsonType))
            .build()
        http.newCall(initReq).execute().use { resp ->
            assertEquals(200, resp.code)
            assertNotNull(resp.header("Mcp-Session-Id"))
            val body = JSONObject(resp.body.string())
            assertEquals("2025-03-26", body.getJSONObject("result").getString("protocolVersion"))
            assertEquals("0.9.27", body.getJSONObject("result").getJSONObject("serverInfo").getString("version"))
        }

        // notifications/initialized -> 202 Accepted with empty body
        val (notifCode, notifBody) = post(s, """{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        assertEquals(202, notifCode)
        assertEquals("", notifBody)

        // tools/list
        val (listCode, listBody) = post(s, """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        assertEquals(200, listCode)
        val tools = JSONObject(listBody).getJSONObject("result").getJSONArray("tools")
        assertEquals(1, tools.length())
        assertEquals("echo", tools.getJSONObject(0).getString("name"))

        // tools/call success & error
        val (callCode, callBody) = post(s, """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"echo","arguments":{"text":"hello"}}}""")
        assertEquals(200, callCode)
        val callRes = JSONObject(callBody).getJSONObject("result")
        assertFalse(callRes.getBoolean("isError"))
        assertEquals("echo:hello", callRes.getJSONArray("content").getJSONObject(0).getString("text"))

        val (_, errBody) = post(s, """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"missing","arguments":{}}}""")
        assertTrue(JSONObject(errBody).getJSONObject("result").getBoolean("isError"))

        // resources/list & resources/read
        val (_, resListBody) = post(s, """{"jsonrpc":"2.0","id":5,"method":"resources/list"}""")
        assertEquals("tiviate://test", JSONObject(resListBody).getJSONObject("result").getJSONArray("resources").getJSONObject(0).getString("uri"))
        val (_, resReadBody) = post(s, """{"jsonrpc":"2.0","id":6,"method":"resources/read","params":{"uri":"tiviate://test"}}""")
        assertEquals("""{"ok":true}""", JSONObject(resReadBody).getJSONObject("result").getJSONArray("contents").getJSONObject(0).getString("text"))

        // Unknown method -> -32601, bad JSON -> 400 / -32700
        val (_, unknownBody) = post(s, """{"jsonrpc":"2.0","id":7,"method":"nope"}""")
        assertEquals(-32601, JSONObject(unknownBody).getJSONObject("error").getInt("code"))
        val (badCode, badBody) = post(s, "{not-json")
        assertEquals(400, badCode)
        assertEquals(-32700, JSONObject(badBody).getJSONObject("error").getInt("code"))

        // Batch request
        val (batchCode, batchBody) = post(s, """[{"jsonrpc":"2.0","id":8,"method":"ping"},{"jsonrpc":"2.0","method":"notifications/initialized"}]""")
        assertEquals(200, batchCode)
        assertEquals(1, JSONArray(batchBody).length())
    }

    @Test
    fun supportsChunkedTransferEncoding() {
        val s = startServer("123456")
        assertTrue(s.start(0..0, bindAddress = loopback))
        val payload = """{"jsonrpc":"2.0","id":9,"method":"ping"}"""
        val chunked = "${payload.length.toString(16)}\r\n$payload\r\n0\r\n\r\n"
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer 123456\r\nTransfer-Encoding: chunked\r\n\r\n$chunked".toByteArray())
                flush()
            }
            val response = sock.getInputStream().bufferedReader().readText()
            assertTrue(response, response.startsWith("HTTP/1.1 200 OK"))
            assertTrue(response, "\"id\":9" in response)
        }
    }

    @Test
    fun restApiAndSkillMdWorkWhenEnabledAndRespectAuthAndGating() {
        val s = startServer("123456", mcpEnabled = false, restEnabled = true)
        assertTrue(s.start(0..0, bindAddress = loopback))

        // MCP endpoint is gated off (404) when only Skill/REST is enabled
        assertEquals(404, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""").first)

        // GET /skill.md is served with the server URL, tool names, and never the fixed code
        http.newCall(Request.Builder().url("http://127.0.0.1:${s.port}/skill.md").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val md = resp.body.string()
            assertTrue(md.contains("name: tiviate"))
            assertTrue(md.contains("http://127.0.0.1:${s.port}"))
            assertTrue(md.contains("`echo`"))
            assertFalse("must never leak the fixed code", "123456" in md)
        }

        // GET /openapi.json serves valid autogenerated OpenAPI 3.0.3 with live server URL and tools
        http.newCall(Request.Builder().url("http://127.0.0.1:${s.port}/openapi.json").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val raw = resp.body.string()
            assertFalse("must never leak the fixed code", "123456" in raw)
            val spec = JSONObject(raw)
            assertEquals("3.0.3", spec.getString("openapi"))
            assertEquals("http://127.0.0.1:${s.port}", spec.getJSONArray("servers").getJSONObject(0).getString("url"))
            assertTrue(spec.getJSONObject("paths").has("/api/tools/echo"))
            assertFalse("MCP path omitted when MCP toggle is off", spec.getJSONObject("paths").has("/mcp"))
        }

        // /api/tools requires Bearer / X-Tiviate-Code auth
        http.newCall(Request.Builder().url("http://127.0.0.1:${s.port}/api/tools").get().build()).execute().use {
            assertEquals(401, it.code)
        }
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.port}/api/tools").header("Authorization", "Bearer 123456").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val obj = JSONObject(resp.body.string())
            assertTrue(obj.getBoolean("ok"))
            assertEquals(1, obj.getInt("count"))
            assertEquals("echo", obj.getJSONArray("tools").getJSONObject(0).getString("name"))
        }

        // POST /api/tools/echo executes tool, unknown tool -> 404, bad JSON -> 400
        val (echoCode, echoBody) = post(s, """{"text":"hi"}""", path = "/api/tools/echo")
        assertEquals(200, echoCode)
        assertEquals("echo:hi", JSONObject(echoBody).getString("result"))

        val (emptyCode, emptyBody) = post(s, "", path = "/api/tools/echo")
        assertEquals(200, emptyCode)
        assertEquals("echo:", JSONObject(emptyBody).getString("result"))

        assertEquals(404, post(s, "{}", path = "/api/tools/nope").first)
        assertEquals(400, post(s, "{bad", path = "/api/tools/echo").first)

        // GET /api/resources and /api/resources/test
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.port}/api/resources").header("X-Tiviate-Code", "123456").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("test", JSONObject(resp.body.string()).getJSONArray("resources").getJSONObject(0).getString("name"))
        }
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.port}/api/resources/test").header("Authorization", "Bearer 123456").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(JSONObject(resp.body.string()).getBoolean("ok"))
        }
    }

    @Test
    fun restEndpointsAreHiddenWhenSkillServerIsOff() {
        val s = startServer("123456", mcpEnabled = true, restEnabled = false)
        assertTrue(s.start(0..0, bindAddress = loopback))
        http.newCall(Request.Builder().url("http://127.0.0.1:${s.port}/skill.md").get().build()).execute().use {
            assertEquals(404, it.code)
        }
        http.newCall(Request.Builder().url("http://127.0.0.1:${s.port}/openapi.json").get().build()).execute().use {
            assertEquals(404, it.code)
        }
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.port}/api/tools").header("Authorization", "Bearer 123456").get().build(),
        ).execute().use {
            assertEquals(404, it.code)
        }
        assertEquals(200, post(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""").first)
    }

    @Test
    fun localOriginAndAddressAndHostChecksBlockPublicCgnatAndSpoofedValues() {
        // DNS-rebinding Origin checks: public domains and CGNAT 100.64/10 must be rejected
        assertFalse(McpServer.isLocalOrigin("https://fc-attacker.example"))
        assertFalse(McpServer.isLocalOrigin("https://fdic.gov"))
        assertFalse(McpServer.isLocalOrigin("https://fe80-evil.example"))
        assertFalse(McpServer.isLocalOrigin("https://evil.example"))
        assertFalse(McpServer.isLocalOrigin("http://100.64.1.2:8787"))
        assertTrue(McpServer.isLocalOrigin("http://localhost:3000"))
        assertTrue(McpServer.isLocalOrigin("http://192.168.1.20:8787"))
        assertTrue(McpServer.isLocalOrigin("http://[fd00::1]:8080"))
        assertTrue(McpServer.isLocalOrigin("http://[fc00::1]"))
        assertTrue(McpServer.isLocalOrigin("http://[fe80::1]"))

        // Peer IP checks: allow loopback, RFC 1918, link-local, IPv6 ULA; block public IPs AND CGNAT 100.64/10
        assertTrue(McpServer.isLocalAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(McpServer.isLocalAddress(InetAddress.getByName("10.0.0.5")))
        assertTrue(McpServer.isLocalAddress(InetAddress.getByName("172.16.0.1")))
        assertTrue(McpServer.isLocalAddress(InetAddress.getByName("192.168.1.20")))
        assertTrue(McpServer.isLocalAddress(InetAddress.getByName("169.254.1.2")))
        assertTrue(McpServer.isLocalAddress(InetAddress.getByName("::1")))
        assertTrue(McpServer.isLocalAddress(InetAddress.getByName("fd00::1")))
        assertFalse(McpServer.isLocalAddress(InetAddress.getByName("100.64.0.1")))
        assertFalse(McpServer.isLocalAddress(InetAddress.getByName("100.127.255.254")))
        assertFalse(McpServer.isLocalAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(McpServer.isLocalAddress(InetAddress.getByName("1.1.1.1")))
        assertFalse(McpServer.isLocalAddress(InetAddress.getByName("2001:4860:4860::8888")))

        // Host header validation accepts ONLY local IP literals, localhost, *.local, and *.home.arpa
        assertTrue(McpServer.isAllowedHostHeader("192.168.1.20:8787"))
        assertTrue(McpServer.isAllowedHostHeader("127.0.0.1"))
        assertTrue(McpServer.isAllowedHostHeader("localhost:8787"))
        assertTrue(McpServer.isAllowedHostHeader("tv.local:8787"))
        assertTrue(McpServer.isAllowedHostHeader("tv.home.arpa:8787"))
        assertTrue(McpServer.isAllowedHostHeader("[fd00::1]:8787"))
        assertTrue(McpServer.isAllowedHostHeader("[::1]:8787"))
        assertFalse(McpServer.isAllowedHostHeader("evil.example"))
        assertFalse(McpServer.isAllowedHostHeader("tv"))
        assertFalse(McpServer.isAllowedHostHeader("8.8.8.8:8787"))
        assertFalse(McpServer.isAllowedHostHeader("100.64.1.2:8787"))
        assertFalse(McpServer.isAllowedHostHeader(".local"))
        assertFalse(McpServer.isAllowedHostHeader("a..local"))
        assertFalse(McpServer.isAllowedHostHeader(".home.arpa"))
        assertFalse(McpServer.isAllowedHostHeader("a..home.arpa"))
        assertFalse(McpServer.isAllowedHostHeader("""192.168.1.1";curl evil.example"""))
        assertFalse(McpServer.isAllowedHostHeader("tv.local\r\nInjected: 1"))
    }

    @Test
    fun chunkedOverflowBodyCapDeadlineTimeoutAndErrorSanitizationAreHandledSafely() {
        val s = McpServer(
            codeProvider = { "123456" },
            tools = { sampleTools },
            callTool = { _, _ -> error("upstream http://secret-provider.example:8080/live.ts failed") },
            resources = { sampleResources },
            mcpEnabled = { true },
            restEnabled = { true },
            clock = { System.nanoTime() / 1_000_000 },
            lockout = PhoneLink.FixedCodeLockout { System.nanoTime() / 1_000_000 },
            headerDeadlineMs = 400L,
            requestDeadlineMs = 1_000L,
        )
        server = s
        assertTrue(s.start(0..0, bindAddress = loopback))

        // Negative chunk size must be rejected cleanly with 413 (never crash)
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer 123456\r\nTransfer-Encoding: chunked\r\n\r\n-1\r\n\r\n".toByteArray())
                flush()
            }
            val resp = sock.getInputStream().bufferedReader().readText()
            assertTrue(resp, resp.startsWith("HTTP/1.1 413"))
        }

        // Huge chunk size (> MAX_BODY / Int overflow) must be rejected cleanly with 413
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer 123456\r\nTransfer-Encoding: chunked\r\n\r\n1\r\na\r\n7fffffff\r\n".toByteArray())
                flush()
            }
            val resp = sock.getInputStream().bufferedReader().readText()
            assertTrue(resp, resp.startsWith("HTTP/1.1 413"))
        }

        // Content-Length > 4 MiB (MAX_BODY) must return 413, invalid Content-Length -> 400
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer 123456\r\nContent-Length: ${McpServer.MAX_BODY + 1}\r\n\r\n".toByteArray())
                flush()
            }
            val resp = sock.getInputStream().bufferedReader().readText()
            assertTrue(resp, resp.startsWith("HTTP/1.1 413"))
        }
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer 123456\r\nContent-Length: abc\r\n\r\n".toByteArray())
                flush()
            }
            val resp = sock.getInputStream().bufferedReader().readText()
            assertTrue(resp, resp.startsWith("HTTP/1.1 400"))
        }

        // Slow client exceeding overall header deadline gets 408 Request Timeout promptly
        Socket("127.0.0.1", s.port).use { sock ->
            sock.soTimeout = 5_000
            sock.getOutputStream().apply {
                write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\n".toByteArray())
                flush()
            }
            val status = sock.getInputStream().bufferedReader().readLine()
            assertEquals("HTTP/1.1 408 Request Timeout", status)
        }

        // Catch-all error handler strips provider server URLs
        val (restCode, restBody) = post(s, "{}", path = "/api/tools/echo")
        assertEquals(400, restCode)
        assertFalse("must strip provider URL", "secret-provider.example" in restBody)
    }

    @Test
    fun subtitleSyncEndToEndWorksOverBothMcpAndSkillRestServer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = (context as TiviateApp).graph
        runBlocking { graph.settings.update { AppSettings() } }
        graph.player.foreground = true
        val mcpTools = McpTools(graph, context)

        val liveServer = McpServer(
            codeProvider = { "123456" },
            tools = { mcpTools.tools },
            callTool = { name, args -> mcpTools.call(name, args) },
            resources = { mcpTools.resources },
            readResource = { uri -> mcpTools.readResource(uri) },
            mcpEnabled = { true },
            restEnabled = { true },
            lockout = PhoneLink.FixedCodeLockout(),
        )
        server = liveServer
        assertTrue(liveServer.start(0..0, bindAddress = loopback))

        // Pump the Robolectric main looper while background HTTP requests invoke tools that dispatch to Dispatchers.Main.
        val io = Executors.newSingleThreadExecutor()
        fun <T> awaitWithMainLooper(block: () -> T): T {
            val future = io.submit<T>(block)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!future.isDone && System.nanoTime() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            return future.get(1, TimeUnit.SECONDS)
        }
        try {
            // 1. Discover subtitle_sync via MCP tools/list
            val (mcpListCode, mcpListBody) = awaitWithMainLooper {
                post(liveServer, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
            }
            assertEquals(200, mcpListCode)
            val mcpToolArr = JSONObject(mcpListBody).getJSONObject("result").getJSONArray("tools")
            val mcpToolNames = (0 until mcpToolArr.length()).map { mcpToolArr.getJSONObject(it).getString("name") }
            assertTrue("MCP tools/list exposes subtitle_sync", "subtitle_sync" in mcpToolNames)

            // 2. Call subtitle_sync via MCP tools/call (set +400 ms globally)
            val (mcpCallCode, mcpCallBody) = awaitWithMainLooper {
                post(
                    liveServer,
                    """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"subtitle_sync","arguments":{"offset_ms":400,"scope":"all"}}}""",
                )
            }
            assertEquals(200, mcpCallCode)
            val mcpResult = JSONObject(mcpCallBody).getJSONObject("result")
            assertFalse(mcpResult.getBoolean("isError"))
            val mcpPayload = JSONObject(mcpResult.getJSONArray("content").getJSONObject(0).getString("text"))
            assertEquals(400, mcpPayload.getInt("active_offset_ms"))
            assertEquals(400, runBlocking { graph.settings.settings.first().subtitleOffsetMs })

            // 3. Discover subtitle_sync via REST GET /api/tools, GET /openapi.json, and GET /skill.md
            awaitWithMainLooper {
                http.newCall(
                    Request.Builder().url("http://127.0.0.1:${liveServer.port}/api/tools")
                        .header("Authorization", "Bearer 123456").get().build(),
                ).execute().use { resp ->
                    assertEquals(200, resp.code)
                    val arr = JSONObject(resp.body.string()).getJSONArray("tools")
                    val names = (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
                    assertTrue("REST /api/tools exposes subtitle_sync", "subtitle_sync" in names)
                }
                http.newCall(Request.Builder().url("http://127.0.0.1:${liveServer.port}/openapi.json").get().build()).execute().use { resp ->
                    assertEquals(200, resp.code)
                    assertTrue(JSONObject(resp.body.string()).getJSONObject("paths").has("/api/tools/subtitle_sync"))
                }
                http.newCall(Request.Builder().url("http://127.0.0.1:${liveServer.port}/skill.md").get().build()).execute().use { resp ->
                    assertEquals(200, resp.code)
                    assertTrue("`subtitle_sync`" in resp.body.string())
                }
            }

            // 4. Call subtitle_sync via REST POST /api/tools/subtitle_sync (shift by -150 ms -> 250 ms, then read, then reset)
            val (restShiftCode, restShiftBody) = awaitWithMainLooper {
                post(liveServer, """{"delta_ms":-150,"scope":"all"}""", path = "/api/tools/subtitle_sync")
            }
            assertEquals(200, restShiftCode)
            val restShiftObj = JSONObject(restShiftBody)
            assertTrue(restShiftObj.getBoolean("ok"))
            assertEquals(250, restShiftObj.getJSONObject("result").getInt("active_offset_ms"))
            assertEquals(250, runBlocking { graph.settings.settings.first().subtitleOffsetMs })

            val (restReadCode, restReadBody) = awaitWithMainLooper {
                post(liveServer, "{}", path = "/api/tools/subtitle_sync")
            }
            assertEquals(200, restReadCode)
            assertEquals(250, JSONObject(restReadBody).getJSONObject("result").getInt("active_offset_ms"))

            val (restResetCode, restResetBody) = awaitWithMainLooper {
                post(liveServer, """{"offset_ms":0,"scope":"all"}""", path = "/api/tools/subtitle_sync")
            }
            assertEquals(200, restResetCode)
            assertEquals(0, JSONObject(restResetBody).getJSONObject("result").getInt("active_offset_ms"))
            assertEquals(0, runBlocking { graph.settings.settings.first().subtitleOffsetMs })
        } finally {
            io.shutdownNow()
        }
    }
}

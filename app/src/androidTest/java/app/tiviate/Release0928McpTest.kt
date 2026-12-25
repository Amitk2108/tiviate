package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.28 on the TV: the local MCP server (PR #204) on a real device, with the fixes made on merging it. */
@RunWith(AndroidJUnit4::class)
class Release0928McpTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val http = OkHttpClient()
    private var playlistId = 0L

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            playlistId = graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "mcp-user", "mcp-pass-7731"), preferHls = true)
            graph.playlists.sync(playlistId).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = playlistId, startFullscreen = true, phoneFixedCode = "246813", mcpEnabled = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.mcp.state.value.running }
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun call(method: String, params: JSONObject = JSONObject(), code: String = "246813", host: String? = null): Pair<Int, String> {
        val body = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).put("params", params).toString()
        val request = Request.Builder().url(graph.mcp.state.value.address!!).post(body.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $code").apply { host?.let { header("Host", it) } }.build()
        return http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
    }

    private fun tool(name: String, args: JSONObject = JSONObject()): String =
        JSONObject(call("tools/call", JSONObject().put("name", name).put("arguments", args)).second).getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")

    @Test
    fun theServerAnswersOnlyTheRightCallerAndKeepsLoginsWhenABackupComesBack() {
        val (status, init) = call("initialize", JSONObject().put("protocolVersion", "2025-03-26"))
        assertEquals(200, status)
        assertTrue(init, "tiviate" in init.lowercase())
        val tools = call("tools/list").second
        assertTrue("subtitle_sync" in tools && "backup" in tools)

        assertEquals("a wrong code", 401, call("ping", code = "000000").first)
        assertEquals("another site's name (DNS rebinding)", 403, call("ping", host = "evil.example").first)

        val backup = tool("backup")
        assertFalse("no Xtream password over the network", "mcp-pass-7731" in backup)

        // Sent back: the TV asks first (Cancel focused), and restoring keeps this TV's own login.
        val pending = tool("restore_backup", JSONObject().put("json", backup))
        assertTrue(pending, "pending_confirmation" in pending)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("restore_json_dialog") }
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("restore_json_cancel").assertIsFocused() }.isSuccess }
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/mcp_restore_tv.png").close()
        Thread.sleep(800)
        rule.onNodeWithTag("restore_json_confirm").activate()
        rule.waitUntil(30_000) { !rule.onAllNodesWithTagExists("restore_json_dialog") } // closes once restored
        val kept = runBlocking { graph.db.playlists().all().single() }
        assertEquals("mcp-user", kept.xtreamUser)
        assertEquals("mcp-pass-7731", kept.xtreamPass)
    }

    @Test
    fun theServerStopsWhenTiviateLeavesTheScreen() {
        assertEquals(200, call("ping").first)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
        rule.waitUntil(10_000) { !graph.mcp.state.value.running }
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.mcp.state.value.running }
        assertEquals(200, call("ping").first)
    }
}

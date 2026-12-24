package app.tiviate.data.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.tiviate.AppGraph
import app.tiviate.TiviateApp
import app.tiviate.data.AppSettings
import app.tiviate.data.MetaEndpoints
import app.tiviate.data.Parental
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class McpToolsTest {
    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private lateinit var mcpTools: McpTools

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        graph = (context as TiviateApp).graph
        runBlocking {
            graph.settings.update { AppSettings() }
            graph.restoreJsonRequest.value = null
            graph.player.unlocked.value = false
        }
        mcpTools = McpTools(graph, context, clock = { 1_700_000_000_000L })
    }

    @After
    fun tearDown() {
        graph.mcp.stop()
    }

    @Test
    fun everyMcpToolHasAUniqueNameAndValidSchema() {
        val names = mcpTools.tools.map { it.name }
        assertEquals("unique tool names", names.size, names.toSet().size)
        Assistant.TOOLS.forEach { t -> assertTrue("includes assistant tool ${t.name}", t.name in names) }
        listOf(
            "now_playing", "list_settings", "add_playlist", "set_api_keys", "list_all_groups",
            "list_group_channels", "move_group", "add_guide", "epg_sources", "backup",
            "restore_backup", "sync_get", "sync_put", "ask", "favorites", "recent_channels",
            "custom_groups", "profiles", "set_channel_number", "restore_channel_name", "restore_group_name",
        ).forEach { expected -> assertTrue("includes $expected", expected in names) }

        mcpTools.tools.forEach { tool ->
            assertEquals(tool.name, "object", tool.schema.getString("type"))
            val props = tool.schema.getJSONObject("properties")
            val required = tool.schema.getJSONArray("required")
            for (i in 0 until required.length()) {
                val reqName = required.getString(i)
                assertTrue("${tool.name} missing required property $reqName", props.has(reqName))
            }
        }
    }

    @Test
    fun settingsDiscoveryAndChangeSettingWork() = runBlocking {
        val listRes = mcpTools.call("list_settings", JSONObject().put("section", "Appearance"))
        assertFalse(listRes.isError)
        val obj = JSONObject(listRes.text)
        assertTrue(obj.getInt("count") > 0)

        val changeRes = mcpTools.call("change_setting", JSONObject().put("id", "setting_show_radar").put("value", "off"))
        assertFalse(changeRes.isError)
        assertFalse(graph.settings.settings.first().showRadar)

        // Protected MCP setting itself cannot be toggled by change_setting
        val protectedRes = mcpTools.call("change_setting", JSONObject().put("id", "setting_mcp_enabled").put("value", "on"))
        assertFalse(graph.settings.settings.first().mcpEnabled)
        assertTrue(protectedRes.text.contains("can't be changed"))
    }

    @Test
    fun organiserGuideBackupAndConfirmedRestoreWork() = runBlocking {
        val pid = graph.db.playlists().insert(PlaylistEntity(name = "Demo", type = PlaylistType.M3U_URL, url = "http://demo.local/list.m3u"))
        graph.settings.update { it.copy(activePlaylistId = pid, phoneFixedCode = "123456", mcpEnabled = true) }
        graph.db.channels().insertAll(
            listOf(
                ChannelEntity(playlistId = pid, stableKey = "k1", number = 1, name = "News One", originalName = "News One", groupName = "News", logoUrl = null, streamUrl = "http://demo.local/1.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null, catchupDays = null, sortIndex = 0, syncStamp = 1L),
                ChannelEntity(playlistId = pid, stableKey = "k2", number = 2, name = "Sports One", originalName = "Sports One", groupName = "Sports", logoUrl = null, streamUrl = "http://demo.local/2.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null, catchupDays = null, sortIndex = 1, syncStamp = 1L),
            ),
        )

        // List all groups & move Sports above News
        val groupsBefore = JSONObject(mcpTools.call("list_all_groups", JSONObject()).text).getJSONArray("groups")
        assertEquals(2, groupsBefore.length())
        val moved = mcpTools.call("move_group", JSONObject().put("name", "Sports").put("by", -1))
        assertFalse(moved.isError)

        // List channels in News, favourite, rename & restore name, set channel number
        val chList = JSONObject(mcpTools.call("list_group_channels", JSONObject().put("group", "News")).text).getJSONArray("channels")
        val chId = chList.getJSONObject(0).getLong("channel_id")
        assertFalse(mcpTools.call("favourite", JSONObject().put("channel_id", chId).put("add", true)).isError)
        assertEquals(1, JSONObject(mcpTools.call("favorites", JSONObject()).text).getJSONArray("favorites").length())
        assertFalse(mcpTools.call("organise", JSONObject().put("action", "rename_channel").put("channel_id", chId).put("name", "Breaking News")).isError)
        assertEquals("Breaking News", graph.db.channels().byId(chId)!!.name)
        assertFalse(mcpTools.call("restore_channel_name", JSONObject().put("channel_id", chId)).isError)
        assertEquals("News One", graph.db.channels().byId(chId)!!.name)
        assertFalse(mcpTools.call("set_channel_number", JSONObject().put("channel_id", chId).put("number", 99)).isError)
        assertEquals(99, graph.db.channels().byId(chId)!!.number)

        // Custom groups
        val created = JSONObject(mcpTools.call("custom_groups", JSONObject().put("action", "create").put("name", "My Picks")).text)
        val gid = created.getLong("group_id")
        assertFalse(mcpTools.call("custom_groups", JSONObject().put("action", "add_channels").put("group_id", gid).put("channel_ids", JSONArray().put(chId))).isError)
        assertEquals(1, JSONObject(mcpTools.call("custom_groups", JSONObject().put("action", "list")).text).getJSONArray("custom_groups").getJSONObject(0).getInt("count"))

        // Add XMLTV guide & list epg_sources
        assertFalse(mcpTools.call("add_guide", JSONObject().put("url", "https://guide.example/epg.xml.gz")).isError)
        assertTrue(mcpTools.call("add_guide", JSONObject().put("url", "ftp://invalid")).isError)
        assertEquals(1, JSONObject(mcpTools.call("epg_sources", JSONObject()).text).getJSONArray("sources").length())

        // API keys set without echoing secrets
        val keyRes = mcpTools.call("set_api_keys", JSONObject().put("tmdb", "secret-tmdb-key"))
        assertFalse(keyRes.isError)
        assertFalse("never echoes secret key", "secret-tmdb-key" in keyRes.text)
        assertEquals("secret-tmdb-key", graph.settings.settings.first().tmdbKey)

        // Backup excludes device-local mcp_* and phone_fixed_code
        val backupRes = mcpTools.call("backup", JSONObject())
        assertFalse(backupRes.isError)
        val backupSettings = JSONObject(backupRes.text).getJSONObject("settings")
        assertFalse(backupSettings.has("mcp_enabled"))
        assertFalse(backupSettings.has("mcp_port"))
        assertFalse(backupSettings.has("phone_fixed_code"))

        // Restore requires explicit TV confirmation (sets graph.restoreJsonRequest rather than replacing immediately)
        assertNull(graph.restoreJsonRequest.value)
        assertTrue(mcpTools.call("restore_backup", JSONObject().put("json", "{}")).isError)
        val restoreRes = mcpTools.call("restore_backup", JSONObject().put("json", backupRes.text))
        assertFalse(restoreRes.isError)
        assertEquals("pending_confirmation", JSONObject(restoreRes.text).getString("status"))
        assertTrue(graph.restoreJsonRequest.value is PendingJsonRestore.Backup)

        // Sync get & confirmed sync_put
        val syncGetRes = mcpTools.call("sync_get", JSONObject())
        assertFalse(syncGetRes.isError)
        val syncPutRes = mcpTools.call("sync_put", JSONObject().put("data", syncGetRes.text))
        assertFalse(syncPutRes.isError)
        assertTrue(graph.restoreJsonRequest.value is PendingJsonRestore.Sync)

        // Resources
        assertNotNull(mcpTools.readResource("tiviate://status"))
        assertNotNull(mcpTools.readResource("tiviate://settings"))
        assertNotNull(mcpTools.readResource("tiviate://playlists"))
    }

    @Test
    fun parentalSettingsLockBlocksMutatingAndSensitiveMcpTools() = runBlocking {
        graph.settings.update { it.copy(pinHash = Parental.hash("1234"), lockSettings = true) }
        graph.player.unlocked.value = false

        assertTrue(mcpTools.call("add_playlist", JSONObject().put("type", "m3u").put("url", "http://x.example/a.m3u")).isError)
        assertTrue(mcpTools.call("set_api_keys", JSONObject().put("tmdb", "abc")).isError)
        assertTrue(mcpTools.call("add_guide", JSONObject().put("url", "http://x.example/g.xml")).isError)
        assertTrue(mcpTools.call("backup", JSONObject()).isError)
        assertTrue(mcpTools.call("sync_get", JSONObject()).isError)
    }

    @Test
    fun setApiKeysWithCheckVerifiesKeysWithoutEchoingSecrets() = runBlocking {
        val mock = MockWebServer()
        mock.start()
        val prevTmdb = MetaEndpoints.tmdb
        try {
            MetaEndpoints.tmdb = mock.url("/").toString().trimEnd('/')
            mock.enqueue(MockResponse().setResponseCode(200).setBody("""{"images":{}}"""))
            val okRes = mcpTools.call("set_api_keys", JSONObject().put("tmdb", "valid-secret-key").put("check", true))
            assertFalse(okRes.isError)
            assertFalse("never echoes secret key", "valid-secret-key" in okRes.text)
            assertEquals("works", JSONObject(okRes.text).getJSONObject("checks").getString("tmdb"))

            mock.enqueue(MockResponse().setResponseCode(401).setBody("""{"status_message":"Invalid API key"}"""))
            val badRes = mcpTools.call("set_api_keys", JSONObject().put("tmdb", "bad-secret-key").put("check", true))
            assertFalse(badRes.isError)
            assertFalse("never echoes secret key", "bad-secret-key" in badRes.text)
            assertEquals("rejected", JSONObject(badRes.text).getJSONObject("checks").getString("tmdb"))

            val driveRes = mcpTools.call(
                "set_api_keys",
                JSONObject().put("drive_id", "drive-client-id-123").put("drive_secret", "drive-client-secret-456"),
            )
            assertFalse(driveRes.isError)
            assertFalse("never echoes drive secret", "drive-client-secret-456" in driveRes.text)
            val saved = graph.settings.settings.first()
            assertEquals("drive-client-id-123", saved.syncDriveClientId)
            assertEquals("drive-client-secret-456", saved.syncDriveClientSecret)
        } finally {
            MetaEndpoints.tmdb = prevTmdb
            mock.shutdown()
        }
    }

    @Test
    fun backgroundPlaybackGuardCoversAllPlaybackTools() = runBlocking {
        graph.player.foreground = false
        for (tool in listOf("play", "previous_channel", "play_title", "play_recording", "multi_view")) {
            val res = mcpTools.call(tool, JSONObject())
            assertTrue("$tool should be blocked in background", res.isError)
            assertTrue("$tool should explain background guard", "background" in res.text.lowercase())
        }
    }

    @Test
    fun docsSkillMdDocumentsEveryExposedTool() {
        val file = File("../docs/SKILL.md").takeIf { it.exists() } ?: File("docs/SKILL.md")
        assertTrue("docs/SKILL.md should exist", file.exists())
        val content = file.readText()
        assertTrue(content.contains("name: tiviate"))
        assertTrue(content.contains("/api/tools"))
        mcpTools.tools.forEach { t ->
            assertTrue("docs/SKILL.md missing tool ${t.name}", "`${t.name}`" in content)
        }
    }
}

package app.tiviate.data.ai

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.tiviate.AppGraph
import app.tiviate.TiviateApp
import app.tiviate.data.AppSettings
import app.tiviate.data.Parental
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows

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
            graph.player.foreground = true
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
        assertTrue("includes subtitle_sync", "subtitle_sync" in names)
        listOf(
            "now_playing", "list_settings", "add_playlist", "list_all_groups",
            "list_group_channels", "move_group", "add_guide", "epg_sources", "backup",
            "restore_backup", "sync_get", "sync_put", "favorites", "recent_channels",
            "custom_groups", "profiles", "set_channel_number", "restore_channel_name", "restore_group_name",
        ).forEach { expected -> assertTrue("includes $expected", expected in names) }

        assertFalse("set_api_keys must not be exposed", "set_api_keys" in names)
        assertFalse("ask must not be exposed", "ask" in names)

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

        // Subtitle sync setting is discoverable via list_settings
        val subSettings = JSONObject(mcpTools.call("list_settings", JSONObject().put("section", "Playback").put("query", "subtitle")).text)
        val subIds = (0 until subSettings.getJSONArray("settings").length()).map {
            subSettings.getJSONArray("settings").getJSONObject(it).getString("id")
        }
        assertTrue("setting_subtitle_sync should be discoverable", "setting_subtitle_sync" in subIds)

        val changeRes = mcpTools.call("change_setting", JSONObject().put("id", "setting_show_radar").put("value", "off"))
        assertFalse(changeRes.isError)
        assertFalse(graph.settings.settings.first().showRadar)

        // Protected MCP setting itself cannot be toggled by change_setting
        val protectedRes = mcpTools.call("change_setting", JSONObject().put("id", "setting_mcp_enabled").put("value", "on"))
        assertFalse(graph.settings.settings.first().mcpEnabled)
        assertTrue(protectedRes.text.contains("can't be changed"))
    }

    @Test
    fun subtitleSyncWorksViaMcpTools() {
        val io = Executors.newSingleThreadExecutor()
        fun <T> runWithMainLooper(block: suspend () -> T): T {
            val future = io.submit<T> { runBlocking { block() } }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!future.isDone && System.nanoTime() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            return future.get(1, TimeUnit.SECONDS)
        }
        try {
            // Initial read
            val initial = JSONObject(runWithMainLooper { mcpTools.call("subtitle_sync", JSONObject()) }.text)
            assertEquals(0, initial.getInt("active_offset_ms"))
            assertEquals(0, initial.getInt("global_offset_ms"))
            assertEquals("all", initial.getString("scope"))

            // Set global offset
            val setAll = JSONObject(runWithMainLooper { mcpTools.call("subtitle_sync", JSONObject().put("offset_ms", 500).put("scope", "all")) }.text)
            assertEquals(500, setAll.getInt("active_offset_ms"))
            assertEquals(500, setAll.getInt("global_offset_ms"))
            assertEquals("all", setAll.getString("scope"))
            assertEquals(500, runBlocking { graph.settings.settings.first().subtitleOffsetMs })

            // now_playing reflects active subtitle_offset_ms
            val np = JSONObject(runWithMainLooper { mcpTools.call("now_playing", JSONObject()) }.text)
            assertEquals(500, np.getInt("subtitle_offset_ms"))

            // Relative shift with delta_ms
            val shifted = JSONObject(runWithMainLooper { mcpTools.call("subtitle_sync", JSONObject().put("delta_ms", -250).put("scope", "all")) }.text)
            assertEquals(250, shifted.getInt("active_offset_ms"))
            assertEquals(250, runBlocking { graph.settings.settings.first().subtitleOffsetMs })

            // Clamps to +/-60,000 ms (SUBTITLE_SYNC_LIMIT_MS)
            val clamped = JSONObject(runWithMainLooper { mcpTools.call("subtitle_sync", JSONObject().put("offset_ms", 999_999).put("scope", "all")) }.text)
            assertEquals(60_000, clamped.getInt("active_offset_ms"))
            assertEquals(60_000, runBlocking { graph.settings.settings.first().subtitleOffsetMs })

            // Reset to 0
            val reset = JSONObject(runWithMainLooper { mcpTools.call("subtitle_sync", JSONObject().put("offset_ms", 0).put("scope", "all")) }.text)
            assertEquals(0, reset.getInt("active_offset_ms"))
            assertEquals(0, runBlocking { graph.settings.settings.first().subtitleOffsetMs })
        } finally {
            io.shutdownNow()
        }
    }

    @Test
    fun backupAndSyncGetStripAllSecretsEvenWithoutSettingsLock() = runBlocking {
        graph.db.playlists().insert(
            PlaylistEntity(
                name = "My Xtream",
                type = PlaylistType.XTREAM,
                xtreamServer = "http://xtream.example:8080",
                xtreamUser = "secret-xtream-user",
                xtreamPass = "secret-xtream-pass",
                epgUrl = "http://epg.example/xmltv.php?username=u1&password=p1",
                detectedEpgUrl = "http://xtream.example:8080/xmltv.php?username=secret-xtream-user&password=secret-xtream-pass",
            ),
        )
        graph.db.playlists().insert(
            PlaylistEntity(
                name = "My M3U",
                type = PlaylistType.M3U_URL,
                url = "https://secret-provider.example/get.php?token=super-secret-m3u",
            ),
        )
        graph.db.playlists().insert(
            PlaylistEntity(
                name = "My Stalker",
                type = PlaylistType.STALKER,
                url = "http://portal.example/c/",
                xtreamUser = "00:1A:79:DE:AD:BE",
                xtreamPass = "SN123456|DEV789",
            ),
        )
        val pinHash = Parental.hash("1234")
        val recoveryHash = Parental.hash("recovery-secret")
        graph.settings.update {
            it.copy(
                phoneFixedCode = "123456",
                mcpEnabled = true,
                tmdbKey = "secret-tmdb-key",
                omdbKey = "secret-omdb-key",
                openSubtitlesKey = "secret-opensub-key",
                aiKey = "secret-ai-key",
                pinHash = pinHash,
                pinRecoveryHash = recoveryHash,
                lockSettings = false,
                watchSync = app.tiviate.data.WatchSync(
                    traktAccount = app.tiviate.data.TrackerAccount("secret-trakt-token", "secret-trakt-refresh", 1L, "me", "id").encode(),
                    simklAccount = app.tiviate.data.TrackerAccount("secret-simkl-token", null, 1L, "me", "id").encode(),
                    traktClientId = "own-trakt-client",
                ),
            )
        }

        val forbiddenSecrets = listOf(
            "secret-trakt-token",
            "secret-trakt-refresh",
            "secret-simkl-token",
            "own-trakt-client",
            "secret-xtream-user",
            "secret-xtream-pass",
            "super-secret-m3u",
            "00:1A:79:DE:AD:BE",
            "SN123456",
            "DEV789",
            "password=p1",
            "secret-tmdb-key",
            "secret-omdb-key",
            "secret-opensub-key",
            "secret-ai-key",
            pinHash,
            recoveryHash,
            "123456",
        )

        for (toolName in listOf("backup", "sync_get")) {
            val res = mcpTools.call(toolName, JSONObject())
            assertFalse("$toolName should succeed", res.isError)
            for (secret in forbiddenSecrets) {
                assertFalse("$toolName must never leak $secret", secret in res.text)
            }
            val settings = JSONObject(res.text).getJSONObject("settings")
            for (key in listOf("tmdb_key", "omdb_key", "opensubtitles_key", "ai_key", "parental_pin_hash", "parental_recovery_hash", "phone_fixed_code", "mcp_enabled", "mcp_port", "trakt_account", "simkl_account", "trakt_client_id")) {
                assertFalse("$toolName settings must omit $key", settings.has(key))
            }
        }
    }

    /** A stripped backup or sync copy sent back (restore_backup, sync_put) keeps this device's logins, keys and PIN. */
    @Test
    fun aStrippedCopySentBackKeepsThisDevicesLoginsKeysAndPin() = runBlocking {
        graph.db.playlists().insert(
            PlaylistEntity(name = "My Xtream", type = PlaylistType.XTREAM, xtreamServer = "http://xtream.example:8080", xtreamUser = "secret-xtream-user", xtreamPass = "secret-xtream-pass"),
        )
        graph.db.playlists().insert(PlaylistEntity(name = "My M3U", type = PlaylistType.M3U_URL, url = "https://secret-provider.example/get.php?token=super-secret-m3u"))
        val pinHash = Parental.hash("1234")
        graph.settings.update { it.copy(tmdbKey = "secret-tmdb-key", pinHash = pinHash, lockSettings = true) }
        val mine = JSONObject(graph.deviceSync.side.snapshot())
        for (toolName in listOf("backup", "sync_get")) {
            graph.player.unlocked.value = true // the viewer entered the PIN on the TV
            val stripped = mcpTools.call(toolName, JSONObject()).text
            assertFalse(stripped, "secret-xtream-pass" in stripped || pinHash in stripped)
            val back = McpTools.withOwnSecrets(stripped, mine)
            for (secret in listOf("secret-xtream-user", "secret-xtream-pass", "super-secret-m3u", "secret-tmdb-key", pinHash)) {
                assertTrue("$toolName sent back must keep $secret", secret in back)
            }
        }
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

        // Dropped tools return unknown tool error
        assertTrue(mcpTools.call("set_api_keys", JSONObject().put("tmdb", "abc")).isError)
        assertTrue(mcpTools.call("ask", JSONObject().put("q", "hello")).isError)

        // Backup & restore confirmation flow
        val backupRes = mcpTools.call("backup", JSONObject())
        assertFalse(backupRes.isError)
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
        assertTrue(mcpTools.call("add_guide", JSONObject().put("url", "http://x.example/g.xml")).isError)
        assertTrue(mcpTools.call("backup", JSONObject()).isError)
        assertTrue(mcpTools.call("sync_get", JSONObject()).isError)
    }

    @Test
    fun mcpServerManagerDoesNotRunInBackground() {
        val enabled = AppSettings(mcpEnabled = true, skillServerEnabled = true, phoneFixedCode = "123456")
        graph.mcp.sync(enabled, foreground = false)
        assertFalse("server must not start while app is in background", graph.mcp.state.value.running)
    }

    @Test
    fun backgroundGuardBlocksPlaybackAndScreenChanges() = runBlocking {
        graph.player.foreground = false
        for (tool in listOf("play", "previous_channel", "play_title", "play_recording", "multi_view", "open_screen")) {
            val res = mcpTools.call(tool, JSONObject())
            assertTrue("$tool should be blocked in background", res.isError)
            assertTrue("$tool should explain background guard", "background" in res.text.lowercase())
        }
        val pipRes = mcpTools.call("player", JSONObject().put("action", "pip"))
        assertTrue("player pip should be blocked in background", pipRes.isError)
        assertTrue("player pip should explain background guard", "background" in pipRes.text.lowercase())
    }

    @Test
    fun skillGuideAndLiveSkillMdAreConsistent() {
        // Committed docs/SKILL.md stays a concise hand-written guide (doesn't break when new Assistant tools are added)
        val file = File("../docs/SKILL.md").takeIf { it.exists() } ?: File("docs/SKILL.md")
        assertTrue("docs/SKILL.md should exist", file.exists())
        val content = file.readText()
        assertTrue(content.contains("name: tiviate"))
        assertTrue(content.contains("/api/tools"))
        assertTrue(content.contains("/openapi.json"))
        assertFalse("removed tool set_api_keys must not be in docs/SKILL.md", "`set_api_keys`" in content)
        assertFalse("removed tool ask must not be in docs/SKILL.md", "`ask`" in content)

        // Live rendered /skill.md automatically includes every live tool including subtitle_sync
        val live = McpSkill.render("http://192.168.1.20:8787", mcpTools.tools)
        mcpTools.tools.forEach { t ->
            assertTrue("live /skill.md missing tool ${t.name}", "`${t.name}`" in live)
        }
        assertTrue("live /skill.md includes subtitle_sync", "`subtitle_sync`" in live)
    }
}

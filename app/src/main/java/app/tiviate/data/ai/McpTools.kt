package app.tiviate.data.ai

import android.content.Context
import android.os.Build
import app.tiviate.APP_NAME
import app.tiviate.APP_NAMES
import app.tiviate.AppGraph
import app.tiviate.BuildConfig
import app.tiviate.core.stalker.StalkerUrls
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.AppSettings
import app.tiviate.data.Category
import app.tiviate.data.MetaRepository
import app.tiviate.data.backup.Backup
import app.tiviate.data.stalker.StalkerBox
import app.tiviate.ui.t
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A restore/sync payload received via MCP that waits for explicit viewer confirmation on screen. */
sealed interface PendingJsonRestore {
    val json: String
    data class Backup(override val json: String) : PendingJsonRestore
    data class Sync(override val json: String) : PendingJsonRestore
}

/**
 * Tools and resources exposed over the local [McpServer]:
 * - Every tool from [Assistant.TOOLS] (playback, search, EPG, library, sports, radar, recordings, reminders, settings, guide linking, diagnostics)
 * - Every PhoneLink / PhoneOrganiser / DeviceSync capability (add playlist, set API keys, organiser group/channel lists & move, add XMLTV guide, backup, confirmed restore, ask, sync_get, confirmed sync_put)
 * - Extra read/organise helpers (now_playing, list_settings, favorites, recent_channels, epg_sources, custom_groups, profiles, set_channel_number, restore_channel_name, restore_group_name)
 *
 * Security: no new privileges over the phone page and built-in assistant. Respects kids profile and parental settings
 * lock, never returns or logs keys/passwords/PIN, and requires on-screen TV confirmation for backup restore and sync apply.
 */
internal class McpTools(
    private val graph: AppGraph,
    private val context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val assistantNames: Set<String> = Assistant.TOOLS.map { it.name }.toSet()

    val tools: List<AiTool> = Assistant.TOOLS + EXTRA_TOOLS

    val resources: List<McpResource> = listOf(
        McpResource("tiviate://status", "Tiviate status", "Current playback state, active playlist, app version and device info."),
        McpResource("tiviate://settings", "Tiviate settings", "All settings in Tiviate with their ids, locations, current values and choices."),
        McpResource("tiviate://playlists", "Tiviate playlists", "Configured playlists, active status and Xtream account status."),
    )

    suspend fun readResource(uri: String): String? {
        if (graph.profiles.kidsOn.first()) return null
        return when (uri) {
            "tiviate://status" -> nowPlaying()
            "tiviate://settings" -> listSettings("", "", graph.settings.settings.first())
            "tiviate://playlists" -> graph.assistant.runTool("playlists", JSONObject()).content
            else -> null
        }
    }

    suspend fun call(name: String, input: JSONObject): McpToolResult {
        if (graph.profiles.kidsOn.first()) {
            return McpToolResult(t("The assistant isn't available in a kids profile."), isError = true)
        }
        if (name in assistantNames) {
            if (name in BACKGROUND_PLAYBACK_TOOLS && !graph.player.foreground) {
                return McpToolResult("Tiviate is in the background. Open Tiviate on the TV/phone screen first to start playback.", isError = true)
            }
            val res = graph.assistant.runTool(name, input)
            applyEffects(res.effects)
            return McpToolResult(res.content, isError = res.error)
        }
        val s = graph.settings.settings.first()
        return when (name) {
            "now_playing" -> McpToolResult(nowPlaying())
            "list_settings" -> McpToolResult(listSettings(input.optString("section"), input.optString("query"), s))
            "add_playlist" -> addPlaylist(input, s)
            "set_api_keys" -> setApiKeys(input, s)
            "list_all_groups" -> listAllGroups(input.optLong("playlist_id", 0).takeIf { it > 0 })
            "list_group_channels" -> listGroupChannels(
                input.optString("group"),
                input.optLong("playlist_id", 0).takeIf { it > 0 },
                input.optBoolean("include_hidden", true),
            )
            "move_group" -> moveGroup(
                input.optString("name"),
                input.optInt("by", 0),
                input.optLong("playlist_id", 0).takeIf { it > 0 },
                s,
            )
            "add_guide" -> addGuide(input.optString("url"), s)
            "epg_sources" -> epgSources()
            "backup" -> backup(s)
            "restore_backup" -> restoreBackup(input.optString("json"), s)
            "sync_get" -> syncGet(s)
            "sync_put" -> syncPut(input.optString("data"), s)
            "ask" -> ask(input.optString("q"))
            "favorites" -> favorites(input.optLong("playlist_id", 0).takeIf { it > 0 })
            "recent_channels" -> recentChannels(input.optLong("playlist_id", 0).takeIf { it > 0 })
            "custom_groups" -> customGroups(input, s)
            "profiles" -> profiles(s)
            "set_channel_number" -> setChannelNumber(input.optLong("channel_id"), input.optInt("number"), s)
            "restore_channel_name" -> restoreChannelName(input.optLong("channel_id"), s)
            "restore_group_name" -> restoreGroupName(input.optString("name"), input.optLong("playlist_id", 0).takeIf { it > 0 }, s)
            else -> McpToolResult("Unknown tool: $name", isError = true)
        }
    }

    private fun applyEffects(effects: List<Assistant.Effect>) {
        effects.filterIsInstance<Assistant.Effect.Go>().lastOrNull()?.let { graph.openScreen.tryEmit(it.screen) }
        if (Assistant.Effect.Pip in effects) graph.enterPip.tryEmit(Unit)
    }

    private fun isLocked(s: AppSettings): Boolean = graph.assistant.isSettingsLocked(s)

    private suspend fun resolvePlaylistId(given: Long?): Long? {
        if (given != null) return given
        val active = graph.settings.settings.first().activePlaylistId
        if (active != null) return active
        return graph.playlists.playlists.first().firstOrNull { it.enabled }?.id
    }

    // ---- Status & settings discovery -------------------------------------------------------------------------------

    private suspend fun nowPlaying(): String {
        val s = graph.settings.settings.first()
        val state = graph.player.engine.state.value
        val c = graph.player.current.value
        val now = clock()
        val onNow = c?.epgRef?.let { ref -> graph.db.epg().programmesFor(listOf(ref), now, now + 1).firstOrNull() }
        val activePlaylist = s.activePlaylistId?.let { graph.playlists.get(it) }
        val activeProfile = if (s.profiles) s.activeProfileId?.let { id -> graph.db.profiles().all().firstOrNull { it.id == id } } else null
        val tracks = if (c != null) {
            runCatching {
                withContext(Dispatchers.Main) {
                    val e = graph.player.engine
                    JSONObject()
                        .put("audio", JSONArray(e.audioTracks().map { (if (it.selected) "* " else "") + it.label }))
                        .put("subtitles", JSONArray(e.textTracks().map { (if (it.selected) "* " else "") + it.label }))
                }
            }.getOrNull()
        } else null
        return JSONObject()
            .put("app", APP_NAME)
            .put("version", BuildConfig.VERSION_NAME)
            .put("device", Build.MODEL ?: "Android")
            .put("playing", state.isPlaying)
            .put("buffering", state.isBuffering)
            .put("paused", state.isPaused)
            .apply {
                if (c != null) {
                    put(
                        "channel",
                        JSONObject()
                            .put("channel_id", c.id)
                            .put("key", c.stableKey)
                            .put("name", c.name)
                            .put("number", c.number)
                            .apply { c.groupName?.let { put("group", it) } },
                    )
                }
                onNow?.let {
                    put(
                        "programme",
                        JSONObject()
                            .put("title", it.title)
                            .put("start_ms", it.startMs)
                            .put("stop_ms", it.stopMs)
                            .put("when", "${Assistant.day(it.startMs)} ${Assistant.time(it.startMs)}–${Assistant.time(it.stopMs)}"),
                    )
                }
                if (state.videoHeight > 0) put("video", "${state.videoWidth}×${state.videoHeight}")
                state.audioLabel?.let { put("audio", it) }
                state.error?.let { put("error", Assistant.withoutServers(it)) }
                tracks?.let { put("tracks", it) }
                activePlaylist?.let {
                    put("active_playlist", JSONObject().put("playlist_id", it.id).put("name", it.name).put("type", it.type.name))
                }
                activeProfile?.let {
                    put("active_profile", JSONObject().put("id", it.id).put("name", it.name).put("kids", it.kids))
                }
            }
            .toString()
    }

    private fun listSettings(section: String, query: String, s: AppSettings): String {
        val sec = section.trim().lowercase()
        val q = query.trim().lowercase()
        val filtered = CATALOGUE.filter { info ->
            (sec.isEmpty() || info.section.lowercase().contains(sec)) &&
                (q.isEmpty() || info.id.lowercase().contains(q) || info.label.lowercase().contains(q) ||
                    info.section.lowercase().contains(q) || info.heading?.lowercase()?.contains(q) == true ||
                    info.caption?.lowercase()?.contains(q) == true)
        }
        val arr = JSONArray()
        filtered.forEach { info ->
            val o = JSONObject()
                .put("id", info.id)
                .put("label", info.label)
                .put("section", info.section)
                .put("changeable", info.change != null)
            info.heading?.let { o.put("heading", it) }
            when (val c = info.change) {
                is Change.Switch -> o.put("current", if (c.get(s)) "on" else "off").put("choices", "on, off")
                is Change.Choice -> o.put("current", c.get(s))
                    .put("choices", c.choices.joinToString(", ") { (v, lbl) -> if (v == lbl) v else "$v ($lbl)" })
                null -> Unit
            }
            arr.put(o)
        }
        return JSONObject()
            .put("count", filtered.size)
            .put("sections", JSONArray(CATALOGUE.map { it.section }.distinct()))
            .put("settings", arr)
            .toString()
    }

    // ---- PhoneLink POST /send equivalents --------------------------------------------------------------------------

    private suspend fun addPlaylist(i: JSONObject, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        val type = i.optString("type").trim().lowercase()
        val given = i.optString("name").trim()
        val repo = graph.playlists
        val id = when (type) {
            "xtream" -> {
                val server = i.optString("server").trim()
                val user = i.optString("username").trim()
                val pass = i.optString("password")
                if (server.isBlank() || user.isBlank() || pass.isBlank()) {
                    return McpToolResult("xtream requires server, username and password.", isError = true)
                }
                repo.addXtream(given.ifBlank { defaultName(server) }, XtreamCredentials(server, user, pass), preferHls = false)
            }
            "m3u" -> {
                val url = i.optString("url").trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    return McpToolResult("m3u url must start with http:// or https://.", isError = true)
                }
                repo.addM3uUrl(given.ifBlank { defaultName(url) }, url, null, null)
            }
            "file" -> {
                val text = i.optString("m3u")
                if (!text.contains("#EXTINF")) {
                    return McpToolResult("m3u content does not look like an M3U playlist (missing #EXTINF).", isError = true)
                }
                val file = File(context.filesDir, "playlists/mcp-${clock()}.m3u").apply {
                    parentFile?.mkdirs()
                    writeText(text)
                }
                val fallback = i.optString("filename").substringBeforeLast('.').ifBlank { "Local playlist" }
                repo.addM3uFile(given.ifBlank { fallback }, file.absolutePath, null)
            }
            "stalker" -> {
                val portal = i.optString("portal").trim()
                if (portal.isBlank()) return McpToolResult("stalker requires portal address.", isError = true)
                val mac = StalkerUrls.mac(i.optString("mac"))
                    ?: return McpToolResult("stalker requires a valid MAC address, e.g. 00:1A:79:12:34:56.", isError = true)
                val box = StalkerBox.encode(i.optString("sn"), i.optString("device_id"))
                repo.addStalker(given.ifBlank { defaultName(portal) }, portal, mac, box = box)
            }
            else -> return McpToolResult("type must be one of xtream, m3u, file, stalker.", isError = true)
        }
        if (s.activePlaylistId == null) {
            graph.settings.update { it.copy(activePlaylistId = id) }
        }
        graph.appScope.launch(Dispatchers.IO) {
            runCatching { repo.sync(id).collect {} }
        }
        val added = repo.get(id)
        return McpToolResult(
            JSONObject()
                .put("ok", true)
                .put("playlist_id", id)
                .put("name", added?.name ?: given)
                .put("type", type)
                .put("syncing", true)
                .toString(),
        )
    }

    private suspend fun setApiKeys(i: JSONObject, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        fun given(key: String): String? = i.optString(key).trim().ifEmpty { null }
        val tmdb = given("tmdb")
        val omdb = given("omdb")
        val openSubtitles = given("opensubtitles")
        val ai = given("ai")
        val driveId = given("drive_id")
        val driveSecret = given("drive_secret")
        val check = i.optBoolean("check", false)
        val updated = buildList {
            if (tmdb != null) add("tmdb")
            if (omdb != null) add("omdb")
            if (openSubtitles != null) add("opensubtitles")
            if (ai != null) add("ai")
            if (driveId != null) add("drive_id")
            if (driveSecret != null) add("drive_secret")
        }
        if (updated.isEmpty()) {
            return McpToolResult("Provide at least one non-empty key: tmdb, omdb, opensubtitles, ai, drive_id, or drive_secret.", isError = true)
        }
        graph.settings.update {
            it.copy(
                tmdbKey = tmdb ?: it.tmdbKey,
                omdbKey = omdb ?: it.omdbKey,
                openSubtitlesKey = openSubtitles ?: it.openSubtitlesKey,
                aiKey = ai ?: it.aiKey,
                syncDriveClientId = driveId ?: it.syncDriveClientId,
                syncDriveClientSecret = driveSecret ?: it.syncDriveClientSecret,
            )
        }
        val out = JSONObject().put("ok", true).put("updated", JSONArray(updated))
        if (check) {
            val checks = JSONObject()
            fun formatCheck(r: MetaRepository.KeyCheck): String = when (r) {
                MetaRepository.KeyCheck.Works -> "works"
                MetaRepository.KeyCheck.Rejected -> "rejected"
                MetaRepository.KeyCheck.Missing -> "missing"
                is MetaRepository.KeyCheck.Failed -> "failed: ${Assistant.withoutServers(r.message)}"
            }
            if (tmdb != null) checks.put("tmdb", formatCheck(graph.meta.check(MetaRepository.Service.TMDB)))
            if (omdb != null) checks.put("omdb", formatCheck(graph.meta.check(MetaRepository.Service.OMDB)))
            if (openSubtitles != null) checks.put("opensubtitles", formatCheck(graph.meta.check(MetaRepository.Service.OPENSUBTITLES)))
            if (ai != null) {
                val cur = graph.settings.settings.first()
                val svc = cur.aiService
                val aiCheck = if (svc == AiService.OFF) {
                    "saved (no AI service selected)"
                } else {
                    val where = cur.aiAddress?.ifBlank { null } ?: svc.address.orEmpty()
                    runCatching {
                        val list = if (svc.isClaude) ClaudeChat.models(graph.http, cur.aiKey.orEmpty(), where)
                        else OpenAiChat.models(graph.http, cur.aiKey, where)
                        "works (${list.size} models)"
                    }.getOrElse { e ->
                        if (e is AiException && e.kind == AiException.Kind.KEY) "rejected"
                        else "failed: ${Assistant.withoutServers(e.message ?: e.javaClass.simpleName)}"
                    }
                }
                checks.put("ai", aiCheck)
            }
            out.put("checks", checks)
        }
        return McpToolResult(out.toString())
    }

    // ---- PhoneOrganiser & EPG endpoints ----------------------------------------------------------------------------

    private suspend fun listAllGroups(playlistId: Long?): McpToolResult {
        val pid = resolvePlaylistId(playlistId) ?: return McpToolResult("No playlist yet.", isError = true)
        val arr = JSONArray()
        graph.channels.allGroups(pid).first().forEach { g ->
            arr.put(
                JSONObject()
                    .put("name", g.name)
                    .put("label", g.label ?: g.name)
                    .put("hidden", g.hidden)
                    .put("count", g.count),
            )
        }
        return McpToolResult(JSONObject().put("playlist_id", pid).put("groups", arr).toString())
    }

    private suspend fun listGroupChannels(group: String, playlistId: Long?, includeHidden: Boolean): McpToolResult {
        val g = group.trim()
        if (g.isEmpty()) return McpToolResult("group is required.", isError = true)
        val pid = resolvePlaylistId(playlistId) ?: return McpToolResult("No playlist yet.", isError = true)
        val favorites = graph.channels.favoriteKeys(pid).first()
        val arr = JSONArray()
        graph.channels.list(pid, Category.Group(g), includeHidden = includeHidden).forEach { c ->
            arr.put(
                JSONObject()
                    .put("channel_id", c.id)
                    .put("key", c.stableKey)
                    .put("name", c.name)
                    .put("number", c.number)
                    .put("hidden", c.hidden)
                    .put("favorite", c.stableKey in favorites)
                    .put("has_guide", c.epgRef != null),
            )
        }
        return McpToolResult(JSONObject().put("playlist_id", pid).put("group", g).put("channels", arr).toString())
    }

    private suspend fun moveGroup(name: String, by: Int, playlistId: Long?, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        if (name.isBlank()) return McpToolResult("name is required.", isError = true)
        if (by == 0) return McpToolResult("by must be non-zero (-1 to move up, 1 to move down).", isError = true)
        val pid = resolvePlaylistId(playlistId) ?: return McpToolResult("No playlist yet.", isError = true)
        val names = graph.channels.allGroups(pid).first().map { it.name }.toMutableList()
        val from = names.indexOf(name)
        if (from < 0) return McpToolResult("Group not found: $name", isError = true)
        val to = (from + by).coerceIn(0, names.lastIndex)
        if (to != from) {
            names.add(to, names.removeAt(from))
            graph.channels.reorderGroups(pid, names)
        }
        return McpToolResult(JSONObject().put("ok", true).put("name", name).put("from", from).put("to", to).toString())
    }

    private suspend fun addGuide(url: String, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        val clean = url.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            return McpToolResult("Guide url must start with http:// or https://.", isError = true)
        }
        val id = graph.playlists.addEpgSource(clean)
        return McpToolResult(JSONObject().put("ok", true).put("source_id", id).toString())
    }

    private suspend fun epgSources(): McpToolResult {
        val arr = JSONArray()
        graph.playlists.epgSources.first().forEach { src ->
            arr.put(
                JSONObject()
                    .put("id", src.id)
                    .put("name", src.name)
                    .put("origin", src.origin.name)
                    .put("enabled", src.enabled)
                    .put("time_offset_min", src.timeOffsetMin)
                    .apply {
                        src.playlistId?.let { put("playlist_id", it) }
                        src.lastSyncAt?.let { put("last_sync_at", it) }
                        src.lastError?.let { put("last_error", Assistant.withoutServers(it)) }
                    },
            )
        }
        return McpToolResult(JSONObject().put("sources", arr).toString())
    }

    private suspend fun backup(s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        val json = Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME).toJson()
        return McpToolResult(json)
    }

    private fun restoreBackup(json: String, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        val err = validateBackupHeader(json)
        if (err != null) return McpToolResult(err, isError = true)
        graph.restoreJsonRequest.value = PendingJsonRestore.Backup(json)
        return McpToolResult(
            JSONObject()
                .put("ok", true)
                .put("status", "pending_confirmation")
                .put("message", "Confirmation dialog shown on the TV. The viewer must confirm on screen to restore the backup.")
                .toString(),
        )
    }

    private suspend fun syncGet(s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        return McpToolResult(graph.deviceSync.side.snapshot())
    }

    private fun syncPut(data: String, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        val err = validateBackupHeader(data)
        if (err != null) return McpToolResult(err, isError = true)
        graph.restoreJsonRequest.value = PendingJsonRestore.Sync(data)
        return McpToolResult(
            JSONObject()
                .put("ok", true)
                .put("status", "pending_confirmation")
                .put("message", "Confirmation dialog shown on the TV. The viewer must confirm on screen to apply the synced setup.")
                .toString(),
        )
    }

    private suspend fun ask(q: String): McpToolResult {
        val question = q.trim().take(1_000)
        if (question.isEmpty()) return McpToolResult("q is required.", isError = true)
        val turn = graph.assistant.ask(question, onScreen = "MCP", device = Build.MODEL ?: "a TV")
        applyEffects(turn.effects)
        if (turn.error != null) {
            return McpToolResult(JSONObject().put("error", turn.error.detail).toString(), isError = true)
        }
        return McpToolResult(JSONObject().put("answer", turn.answer.ifEmpty { "Done." }).toString())
    }

    // ---- Easy extra read & organise tools --------------------------------------------------------------------------

    private suspend fun favorites(playlistId: Long?): McpToolResult {
        val pid = resolvePlaylistId(playlistId) ?: return McpToolResult("No playlist yet.", isError = true)
        val now = clock()
        val arr = JSONArray()
        graph.channels.list(pid, Category.Favorites).forEach { c ->
            val onNow = c.epgRef?.let { ref -> graph.db.epg().programmesFor(listOf(ref), now, now + 1).firstOrNull() }
            arr.put(
                JSONObject()
                    .put("channel_id", c.id)
                    .put("key", c.stableKey)
                    .put("name", c.name)
                    .put("number", c.number)
                    .apply {
                        c.groupName?.let { put("group", it) }
                        onNow?.let { put("on_now", "${it.title} (${Assistant.time(it.startMs)}–${Assistant.time(it.stopMs)})") }
                    },
            )
        }
        return McpToolResult(JSONObject().put("playlist_id", pid).put("favorites", arr).toString())
    }

    private suspend fun recentChannels(playlistId: Long?): McpToolResult {
        val pid = resolvePlaylistId(playlistId) ?: return McpToolResult("No playlist yet.", isError = true)
        val now = clock()
        val arr = JSONArray()
        graph.channels.list(pid, Category.Recent).take(30).forEach { c ->
            val onNow = c.epgRef?.let { ref -> graph.db.epg().programmesFor(listOf(ref), now, now + 1).firstOrNull() }
            arr.put(
                JSONObject()
                    .put("channel_id", c.id)
                    .put("key", c.stableKey)
                    .put("name", c.name)
                    .put("number", c.number)
                    .apply {
                        c.groupName?.let { put("group", it) }
                        onNow?.let { put("on_now", "${it.title} (${Assistant.time(it.startMs)}–${Assistant.time(it.stopMs)})") }
                    },
            )
        }
        return McpToolResult(JSONObject().put("playlist_id", pid).put("recent", arr).toString())
    }

    private suspend fun customGroups(i: JSONObject, s: AppSettings): McpToolResult {
        val action = i.optString("action").trim().lowercase()
        val pid = resolvePlaylistId(i.optLong("playlist_id", 0).takeIf { it > 0 })
            ?: return McpToolResult("No playlist yet.", isError = true)
        if (action == "list") {
            val arr = JSONArray()
            graph.channels.customGroups(pid).first().forEach { g ->
                val keys = graph.channels.customGroupKeys(g.id)
                arr.put(JSONObject().put("group_id", g.id).put("name", g.name).put("count", keys.size))
            }
            return McpToolResult(JSONObject().put("playlist_id", pid).put("custom_groups", arr).toString())
        }
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        return when (action) {
            "create" -> {
                val name = i.optString("name").trim()
                val id = graph.channels.createCustomGroup(pid, name)
                    ?: return McpToolResult("name is required.", isError = true)
                McpToolResult(JSONObject().put("ok", true).put("group_id", id).put("name", name).toString())
            }
            "rename" -> {
                val gid = i.optLong("group_id", 0).takeIf { it > 0 } ?: return McpToolResult("group_id is required.", isError = true)
                val name = i.optString("name").trim().ifEmpty { return McpToolResult("name is required.", isError = true) }
                graph.channels.renameCustomGroup(gid, name)
                McpToolResult(JSONObject().put("ok", true).put("group_id", gid).put("name", name).toString())
            }
            "add_channels", "remove_channels" -> {
                val gid = i.optLong("group_id", 0).takeIf { it > 0 } ?: return McpToolResult("group_id is required.", isError = true)
                val ids = i.optJSONArray("channel_ids") ?: return McpToolResult("channel_ids array is required.", isError = true)
                val keys = (0 until ids.length()).mapNotNull { graph.db.channels().byId(ids.optLong(it))?.stableKey }
                if (keys.isEmpty()) return McpToolResult("No matching channels found.", isError = true)
                if (action == "add_channels") graph.channels.addToCustomGroup(gid, keys)
                else graph.channels.removeFromCustomGroup(gid, keys)
                McpToolResult(JSONObject().put("ok", true).put("group_id", gid).put("count", keys.size).toString())
            }
            else -> McpToolResult("action must be list, create, rename, add_channels, or remove_channels.", isError = true)
        }
    }

    private suspend fun profiles(s: AppSettings): McpToolResult {
        val list = graph.db.profiles().all()
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("kids", p.kids)
                    .put("active", p.id == s.activeProfileId),
            )
        }
        return McpToolResult(JSONObject().put("enabled", s.profiles).put("profiles", arr).toString())
    }

    private suspend fun setChannelNumber(channelId: Long, number: Int, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        if (number <= 0) return McpToolResult("number must be a positive integer.", isError = true)
        val c = graph.db.channels().byId(channelId) ?: return McpToolResult("No channel $channelId.", isError = true)
        val swappedWith = graph.channels.setNumber(c, number)
        return McpToolResult(
            JSONObject()
                .put("ok", true)
                .put("channel_id", c.id)
                .put("name", c.name)
                .put("number", number)
                .apply { swappedWith?.let { put("swapped_with", it) } }
                .toString(),
        )
    }

    private suspend fun restoreChannelName(channelId: Long, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        val c = graph.db.channels().byId(channelId) ?: return McpToolResult("No channel $channelId.", isError = true)
        graph.channels.restoreChannelName(c)
        val updated = graph.db.channels().byId(channelId)
        return McpToolResult(JSONObject().put("ok", true).put("channel_id", c.id).put("name", updated?.name ?: c.name).toString())
    }

    private suspend fun restoreGroupName(name: String, playlistId: Long?, s: AppSettings): McpToolResult {
        if (isLocked(s)) return McpToolResult("Settings are locked with a PIN.", isError = true)
        if (name.isBlank()) return McpToolResult("name is required.", isError = true)
        val pid = resolvePlaylistId(playlistId) ?: return McpToolResult("No playlist yet.", isError = true)
        graph.channels.renameGroup(pid, name, null)
        return McpToolResult(JSONObject().put("ok", true).put("name", name).toString())
    }

    companion object {
        internal fun validateBackupHeader(json: String): String? {
            if (json.isBlank()) return "Backup JSON is empty."
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return "Invalid JSON."
            if (root.optString("app") !in APP_NAMES) return "Not a $APP_NAME backup."
            if (root.optInt("format") !in 1..Backup.FORMAT) return "Unsupported backup format version."
            if (root.optJSONObject("tables") == null) return "Backup is missing tables."
            return null
        }

        private fun defaultName(address: String): String =
            address.trim().substringAfter("://").substringBefore('/').substringBefore(':').ifBlank { "Playlist" }

        private val BACKGROUND_PLAYBACK_TOOLS = setOf("play", "previous_channel", "play_title", "play_recording", "multi_view")

        internal val EXTRA_TOOLS: List<AiTool> = listOf(
            Assistant.tool(
                "now_playing",
                "Current playback state: playing channel, current programme, video/audio details, tracks, active playlist, active profile, app version and device.",
            ),
            Assistant.tool(
                "list_settings",
                "List Tiviate settings with their ids, sections, current values and allowed choices. Optionally filter by section or search query. Use this to find setting ids for change_setting or setting_details.",
                "section" to "string?:Filter by section name (e.g. Playback, Appearance, General, TV guide, Sports, Remote control)",
                "query" to "string?:Filter by keyword in id, label or description",
            ),
            Assistant.tool(
                "add_playlist",
                "Add a playlist to Tiviate and start loading it (same as the phone link's playlist form): xtream (server, username, password), m3u (url), file (m3u text, optional filename), or stalker (portal, mac, optional sn and device_id).",
                "type" to "enum:xtream,m3u,file,stalker:Playlist type",
                "name" to "string?:Optional display name for the playlist",
                "server" to "string?:Xtream server URL (e.g. http://provider.example:8080)",
                "username" to "string?:Xtream username",
                "password" to "string?:Xtream password",
                "url" to "string?:M3U playlist URL (http or https)",
                "m3u" to "string?:Raw M3U file contents (must include #EXTINF)",
                "filename" to "string?:Optional filename when type=file",
                "portal" to "string?:Stalker portal URL (e.g. http://portal.example/c/)",
                "mac" to "string?:Stalker MAC address (e.g. 00:1A:79:12:34:56)",
                "sn" to "string?:Stalker serial number (optional)",
                "device_id" to "string?:Stalker device ID (optional)",
            ),
            Assistant.tool(
                "set_api_keys",
                "Set one or more API keys (same as the phone link's API keys form). Omitted or blank fields stay as they are. Set check=true to verify TMDB, OMDb, OpenSubtitles and AI keys against their services.",
                "tmdb" to "string?:TMDB API key",
                "omdb" to "string?:OMDb API key",
                "opensubtitles" to "string?:OpenSubtitles API key",
                "ai" to "string?:AI assistant API key",
                "drive_id" to "string?:Google Drive OAuth client ID for Sync",
                "drive_secret" to "string?:Google Drive OAuth client secret for Sync",
                "check" to "boolean?:Verify updated TMDB/OMDb/OpenSubtitles/AI keys against their online services (default false)",
            ),
            Assistant.tool(
                "list_all_groups",
                "List every group in a playlist, including hidden groups, with their provider name, display label, hidden state and channel count.",
                "playlist_id" to "integer?:Playlist id (defaults to active playlist)",
            ),
            Assistant.tool(
                "list_group_channels",
                "List all channels in a group (including hidden ones by default) with channel_id, key, name, number, hidden, favorite and has_guide.",
                "group" to "string:Provider group name (from list_all_groups)",
                "playlist_id" to "integer?:Playlist id (defaults to active playlist)",
                "include_hidden" to "boolean?:Include hidden channels (default true)",
            ),
            Assistant.tool(
                "move_group",
                "Move a provider group up or down in the groups list.",
                "name" to "string:Provider group name",
                "by" to "integer:Relative offset (-1 moves up, 1 moves down)",
                "playlist_id" to "integer?:Playlist id (defaults to active playlist)",
            ),
            Assistant.tool(
                "add_guide",
                "Add an XMLTV TV guide link (http or https) to Tiviate.",
                "url" to "string:XMLTV guide URL (http:// or https://)",
            ),
            Assistant.tool(
                "epg_sources",
                "List configured TV guide (XMLTV) sources and their sync status.",
            ),
            Assistant.tool(
                "backup",
                "Export Tiviate's full setup backup JSON (playlists, favourites, groups, channel edits, progress and settings; device-local keys/codes are excluded).",
            ),
            Assistant.tool(
                "restore_backup",
                "Request restoring a Tiviate backup JSON. Validates the backup and opens a confirmation dialog on the TV screen so the viewer must explicitly confirm before replacing the setup.",
                "json" to "string:Backup JSON exported by Tiviate",
            ),
            Assistant.tool(
                "sync_get",
                "Export this device's sync snapshot JSON (same as Wi-Fi sync's sync_get).",
            ),
            Assistant.tool(
                "sync_put",
                "Request applying another device's sync snapshot JSON (same as Wi-Fi sync's sync_put). Opens a confirmation dialog on the TV screen before applying.",
                "data" to "string:Sync snapshot JSON from sync_get",
            ),
            Assistant.tool(
                "ask",
                "Send a natural-language question to Tiviate's built-in AI assistant (requires an AI service configured in Settings → AI assistant).",
                "q" to "string:The question or command (at most 1000 characters)",
            ),
            Assistant.tool(
                "favorites",
                "List favourite channels in a playlist with what is on now.",
                "playlist_id" to "integer?:Playlist id (defaults to active playlist)",
            ),
            Assistant.tool(
                "recent_channels",
                "List recently watched channels in a playlist with what is on now.",
                "playlist_id" to "integer?:Playlist id (defaults to active playlist)",
            ),
            Assistant.tool(
                "custom_groups",
                "Manage viewer-created custom groups: list, create, rename, add_channels or remove_channels.",
                "action" to "enum:list,create,rename,add_channels,remove_channels:What to do",
                "playlist_id" to "integer?:Playlist id (defaults to active playlist)",
                "group_id" to "integer?:Custom group id (for rename, add_channels, remove_channels)",
                "name" to "string?:Group name (for create or rename)",
                "channel_ids" to "integer[]?:Channel ids (for add_channels or remove_channels)",
            ),
            Assistant.tool(
                "profiles",
                "List household profiles (read-only) and whether profiles are enabled.",
            ),
            Assistant.tool(
                "set_channel_number",
                "Assign a custom channel number to a channel (swaps with any channel already using that number).",
                "channel_id" to "integer:The channel_id",
                "number" to "integer:The new positive channel number",
            ),
            Assistant.tool(
                "restore_channel_name",
                "Restore a renamed channel back to its original playlist name.",
                "channel_id" to "integer:The channel_id",
            ),
            Assistant.tool(
                "restore_group_name",
                "Restore a renamed group back to its original provider name.",
                "name" to "string:Provider group name",
                "playlist_id" to "integer?:Playlist id (defaults to active playlist)",
            ),
        )
    }
}

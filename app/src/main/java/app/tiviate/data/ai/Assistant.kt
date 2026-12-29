package app.tiviate.data.ai

import android.content.Context
import app.tiviate.AppGraph
import app.tiviate.data.AppSettings
import app.tiviate.data.EventLog
import app.tiviate.data.ProgrammeHit
import app.tiviate.data.Reminders
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.ui.I18n
import app.tiviate.ui.Screen
import app.tiviate.ui.t
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * "Ask Tiviate" (owner, 21 Dec 2026): the viewer asks in their own words, with their own AI key, and the AI uses
 * Tiviate's tools to find, play, record and remind, to change settings (each with Undo) and to explain how things
 * work and why a channel won't play. One conversation at a time, kept while Tiviate runs.
 *
 * What goes to the AI service: the questions, and the names of channels, programmes, films and settings the tools
 * look up for them. Never logins, keys, playlist links or the PIN; the log lines it reads have their servers taken out.
 */
class Assistant internal constructor(
    private val graph: AppGraph,
    private val context: Context,
    /** Tests give their own; the app makes one from the settings. */
    private val connect: ((AppSettings, String, List<AiTool>) -> AiChat)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(graph: AppGraph, context: Context) : this(graph, context, null)

    sealed interface Effect {
        /** A setting it changed: the screen offers Undo. */
        data class Changed(val id: String, val label: String, val from: String, val to: String, val undone: Boolean = false) : Effect

        /** A setting it explained: the screen offers "Open it". */
        data class ShowSetting(val section: String, val id: String, val label: String) : Effect

        /** Somewhere to go once the answer is shown (a film's page, a screen, the player after an archive programme). */
        data class Go(val screen: Screen) : Effect

        /** A channel it started: Tiviate goes fullscreen on it. */
        data class Played(val name: String) : Effect

        /** A playback problem it looked at: the screen offers "Send a report to the developer" (owner, 21 Dec). */
        data object OfferReport : Effect

        /** A report it sent because the viewer asked: its number. */
        data class ReportSent(val number: Int) : Effect

        /** Something it changed that isn't a setting (a hidden channel, a renamed group, a guide link): the screen offers Undo. */
        data class Undoable(val id: Int, val label: String, val undo: suspend () -> Unit, val undone: Boolean = false) : Effect

        /** The player into picture-in-picture (needs the screen's activity). */
        data object Pip : Effect
    }

    data class Turn(val question: String, val answer: String, val effects: List<Effect> = emptyList(), val error: AiException? = null)

    private val _turns = MutableStateFlow<List<Turn>>(emptyList())
    val turns: StateFlow<List<Turn>> = _turns

    /** What it is doing now ("Looking up channels…"), or null when it waits for the viewer. */
    private val _working = MutableStateFlow<String?>(null)
    val working: StateFlow<String?> = _working

    private var chat: AiChat? = null
    private var chatFor: String? = null

    /** Report 321: the service and model whose limit (Groq's free plan: 8000 tokens a minute) the full settings list exceeds. */
    private var compactFor: String? = null

    /**
     * The conversation kept on the device (owner, 21 Dec: remember it after a restart): its turns as shown, and the
     * service's own messages to carry on with the same service and model. "New conversation" deletes it.
     */
    private val saved = java.io.File(context.filesDir, "assistant.json")
    private var savedChat: Pair<String, JSONArray>? = null

    init {
        runCatching {
            if (saved.exists()) {
                val o = JSONObject(saved.readText())
                val list = o.optJSONArray("turns") ?: JSONArray()
                _turns.value = (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let { Turn(it.optString("q"), it.optString("a")) } }
                o.optJSONArray("messages")?.takeIf { it.length() <= MAX_KEPT_MESSAGES }?.let { savedChat = o.optString("key") to it }
            }
        }
    }

    private fun save() {
        val c = chat
        runCatching {
            val o = JSONObject().put("turns", JSONArray().apply { _turns.value.filter { it.error == null }.takeLast(MAX_KEPT_TURNS).forEach { put(JSONObject().put("q", it.question).put("a", it.answer)) } })
            if (c != null) o.put("key", chatFor).put("messages", c.history())
            saved.writeText(o.toString())
        }
    }

    fun newConversation() {
        chat = null
        savedChat = null
        _turns.value = emptyList()
        runCatching { saved.delete() }
    }

    /** Asks the AI, running its tools until it answers (at most [MAX_ROUNDS] rounds). */
    suspend fun ask(question: String, onScreen: String? = null, device: String = "a TV"): Turn {
        val q = question.trim()
        if (q.isEmpty()) return Turn(q, "")
        val effects = mutableListOf<Effect>()
        val turn = try {
            if (graph.profiles.kidsOn.first()) throw AiException(AiException.Kind.OTHER, app.tiviate.ui.t("The assistant isn't available in a kids profile."))
            var s = withModel(graph.settings.settings.first())
            var chat = chatFor(s, device)
            _working.value = app.tiviate.ui.t("Thinking…")
            var first: AiReply? = null
            var busyRetried = false
            val tried = mutableSetOf<String>()
            while (first == null) {
                first = try {
                    chat.ask(context(q, onScreen))
                } catch (e: AiException) {
                    val service = "${s.aiService}|${s.aiModel ?: s.aiService.defaultModel}|${s.aiAddress?.ifBlank { null } ?: s.aiService.address}"
                    s.aiModel?.let(tried::add)
                    // Reports 331, 417, 423-428: the chosen model was retired ("no longer available to new users"), and so was
                    // the next "flash" one: the model the service names instead, else the newest other, up to MODEL_TRIES, kept.
                    // Report 450: Gemini still "experiencing high demand" after a second try: another of its models answers this
                    // question (the viewer's choice is kept for the next).
                    val busyAgain = e.kind == AiException.Kind.BUSY && busyRetried
                    val other = if ((e.kind == AiException.Kind.MODEL || busyAgain) && tried.size <= MODEL_TRIES) otherModel(s, e, tried, keep = !busyAgain) else null
                    when {
                        // Report 326: Gemini "experiencing high demand" passes in seconds: asked once more before giving up.
                        e.kind == AiException.Kind.BUSY && !busyRetried -> {
                            busyRetried = true
                            EventLog.note("Assistant", "busy: asking once more")
                            kotlinx.coroutines.delay(BUSY_RETRY_MS)
                        }
                        other != null -> s = other
                        !tooLarge(e) || compactFor == service -> throw e
                        else -> {
                            // Report 321: too large for this service's plan: asked again with the settings' names only, and so from now on.
                            EventLog.note("Assistant", "too large for ${s.aiService}: asking with the short settings list")
                            compactFor = service
                        }
                    }
                    this.chat = null
                    chat = chatFor(s, device)
                    null
                }
            }
            var reply: AiReply = first
            var rounds = 0
            while (reply is AiReply.Tools && rounds++ < MAX_ROUNDS) {
                val results = reply.calls.map { call ->
                    _working.value = step(call.name)
                    runCatching { run(call, s, effects) }.getOrElse { e ->
                        EventLog.note("Assistant", "${call.name} failed: ${e.message ?: e.javaClass.simpleName}")
                        ToolResult(call.id, "Failed: ${e.message ?: e.javaClass.simpleName}", error = true)
                    }
                }
                _working.value = app.tiviate.ui.t("Thinking…")
                reply = chat.answer(results)
            }
            val answer = when (reply) {
                is AiReply.Done -> reply.text
                is AiReply.Tools -> reply.text.ifEmpty { app.tiviate.ui.t("That took too many steps. Could you ask in another way?") }
            }
            Turn(q, answer, effects)
        } catch (e: AiException) {
            EventLog.note("Assistant", "${e.kind}: ${e.detail.take(200)}")
            // A failed exchange can leave the conversation half-way (tools asked, never answered): the next question starts afresh.
            chat = null
            Turn(q, "", effects, e)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Anything else (an answer in a shape no service should send): shown as an error, never a crash.
            EventLog.note("Assistant", "${e.javaClass.simpleName}: ${e.message?.take(200)}")
            chat = null
            Turn(q, "", effects, AiException(AiException.Kind.OTHER, e.message ?: e.javaClass.simpleName))
        } finally {
            _working.value = null
        }
        _turns.value = _turns.value + turn
        save()
        return turn
    }

    /** Undoes [u] (organising, a guide link) and marks it undone. */
    suspend fun undo(u: Effect.Undoable) {
        runCatching { u.undo() }
        _turns.value = _turns.value.map { t -> t.copy(effects = t.effects.map { if (it == u) u.copy(undone = true) else it }) }
    }

    /** Puts a setting back as it was before [changed]. */
    suspend fun undo(changed: Effect.Changed) {
        val info = CATALOGUE.firstOrNull { it.id == changed.id } ?: return
        graph.settings.update { s -> apply(info, s, changed.from) ?: s }
        info.after?.let { runCatching { it(graph, context, graph.settings.settings.first()) } }
        _turns.value = _turns.value.map { t -> t.copy(effects = t.effects.map { if (it == changed) changed.copy(undone = true) else it }) }
    }

    /**
     * Reports 333–335 (Groq, "No model chosen" three times): a service without a default model, none picked yet, takes the
     * likeliest chat model from the service's own list, saved as the viewer's choice. [avoid]: one that just failed.
     */
    /** Another model for a [e] that says this one can't be used: the one the service suggests, else [pickModel]'s, kept. */
    private suspend fun otherModel(s: AppSettings, e: AiException, tried: Set<String>, keep: Boolean = true): AppSettings? {
        if (s.aiService.defaultModel != null || s.aiService == AiService.OFF) return null
        val address = s.aiAddress?.ifBlank { null } ?: s.aiService.address ?: return null
        val models = runCatching { OpenAiChat.models(graph.http, s.aiKey, address) }.getOrDefault(emptyList())
        val left = models.filter { m -> tried.none { sameModel(it, m) } }
        val pick = suggestedModel(e.detail)?.let { named -> left.firstOrNull { sameModel(it, named) } ?: named.takeIf { models.isEmpty() && tried.none { t -> sameModel(t, named) } } }
            ?: pickModel(left) ?: return null
        EventLog.note("Assistant", "${s.aiModel} unavailable: using $pick" + if (keep) "" else " for this question")
        if (keep) graph.settings.update { it.copy(aiModel = pick) }
        return s.copy(aiModel = pick)
    }

    private suspend fun withModel(s: AppSettings, avoid: String? = null): AppSettings {
        if (s.aiModel != null || s.aiService.defaultModel != null || s.aiService == AiService.OFF) return s
        val address = s.aiAddress?.ifBlank { null } ?: s.aiService.address ?: return s
        if (s.aiService.needsKey && s.aiKey.isNullOrBlank()) return s
        // Reports 461, 468-470: a key the service refused or an Ollama it couldn't reach showed as "No model chosen". The
        // service's own answer is the one to show.
        val models = try {
            OpenAiChat.models(graph.http, s.aiKey, address)
        } catch (e: AiException) {
            throw e
        } catch (e: java.io.IOException) {
            throw AiException(AiException.Kind.NETWORK, e.message ?: e.javaClass.simpleName)
        }
        val pick = pickModel(models, avoid) ?: return s
        EventLog.note("Assistant", "${if (avoid == null) "no model chosen" else "$avoid unavailable"}: using $pick")
        graph.settings.update { it.copy(aiModel = pick) }
        return s.copy(aiModel = pick)
    }

    private fun chatFor(s: AppSettings, device: String): AiChat {
        val service = s.aiService
        if (service == AiService.OFF) throw AiException(AiException.Kind.KEY, "No AI service chosen")
        // The key first: without one no model can be listed, and "No model chosen" hid the real cause (report 397).
        if (service.needsKey && s.aiKey.isNullOrBlank()) throw AiException(AiException.Kind.KEY, "No key")
        val model = s.aiModel ?: service.defaultModel ?: throw AiException(AiException.Kind.MODEL, "No model chosen")
        val address = s.aiAddress?.ifBlank { null } ?: service.address ?: throw AiException(AiException.Kind.OTHER, "No address")
        val compact = compactFor == "$service|$model|$address"
        val key = "$service|$model|$address|${s.aiKey.hashCode()}|${I18n.current}|$device|$compact"
        chat?.takeIf { chatFor == key }?.let { return it }
        val system = app.tiviate.branded(systemPrompt(device, compact)) // TVphile on Google Play
        // The same service, model and key as the kept conversation: it carries on from there.
        val history = savedChat?.takeIf { it.first == key }?.second
        savedChat = null
        val made = connect?.invoke(s, system, TOOLS) ?: newChat(graph.http, s, system, TOOLS, history)
        chat = made
        chatFor = key
        return made
    }

    /** The question with what the AI can't know: the time, the screen and the channel on. */
    private fun context(question: String, onScreen: String?): String {
        val now = Date(clock())
        val when_ = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH).format(now)
        val playing = graph.player.current.value?.name
        return buildString {
            append("[Now: ").append(when_).append(" (").append(java.util.TimeZone.getDefault().id).append(")")
            onScreen?.let { append(". On screen: ").append(it) }
            playing?.let { append(". Playing: ").append(it) }
            append(".]\n").append(question)
        }
    }

    private fun step(tool: String): String = app.tiviate.ui.t(
        when (tool) {
            "search", "whats_on", "groups", "radar", "sports", "library" -> "Looking in your channels and the TV guide…"
            "change_setting", "setting_details" -> "Looking at the settings…"
            "playback_check" -> "Checking what happened…"
            else -> "On it…"
        },
    )

    /** Result of running a single assistant tool directly (used by the local MCP server and tests). */
    internal data class DirectToolResult(val content: String, val error: Boolean, val effects: List<Effect>)

    /** Runs one tool from [TOOLS] directly, respecting the kids profile and parental settings lock. */
    internal suspend fun runTool(name: String, input: JSONObject): DirectToolResult {
        if (graph.profiles.kidsOn.first()) {
            return DirectToolResult(t("The assistant isn't available in a kids profile."), error = true, effects = emptyList())
        }
        val s = graph.settings.settings.first()
        val effects = mutableListOf<Effect>()
        val result = runCatching { run(ToolCall("direct", name, input), s, effects) }.getOrElse { e ->
            val safe = withoutServers(e.message ?: e.javaClass.simpleName)
            EventLog.note("Assistant", "$name failed: $safe")
            ToolResult("direct", "Failed: $safe", error = true)
        }
        return DirectToolResult(result.content, result.error, effects)
    }

    internal fun isSettingsLocked(s: AppSettings): Boolean = locked(s)

    // ---- The tools ----------------------------------------------------------------------------------------------

    private suspend fun run(call: ToolCall, s: AppSettings, effects: MutableList<Effect>): ToolResult {
        val i = call.input
        val out = when (call.name) {
            "search" -> search(i.optString("query"))
            "whats_on" -> whatsOn(i.optLong("channel_id", 0).takeIf { it > 0 })
            "play" -> if (i.optLong("channel_id", 0) <= 0 && i.optInt("number", 0) > 0) playNumber(i.optInt("number"), effects)
                else play(i.optLong("channel_id"), i.optLong("start_ms", 0).takeIf { it > 0 }, effects)
            "previous_channel" -> previousChannel(effects)
            "favourite" -> favourite(i.optLong("channel_id"), i.optBoolean("add", true))
            "groups" -> groups(i.optString("group"))
            "player" -> player(i.optString("action"), i.optString("value"), effects)
            "subtitle_sync" -> subtitleSync(
                offsetMs = if (i.has("offset_ms") && !i.isNull("offset_ms")) i.optInt("offset_ms") else null,
                deltaMs = if (i.has("delta_ms") && !i.isNull("delta_ms")) i.optInt("delta_ms") else null,
                scope = i.optString("scope").ifBlank { null },
                s = s,
            )
            "remind" -> remind(i.optLong("channel_id"), i.optLong("start_ms"))
            "record" -> record(i.optLong("channel_id"), i.optLong("start_ms", 0).takeIf { it > 0 }, s, i.optBoolean("every_episode", false))
            "recordings_and_reminders" -> recordingsAndReminders(s)
            "cancel" -> cancel(i.optString("kind"), i.optString("id"), s)
            "library" -> library(i.optString("list"), i.optString("kind"), i.optString("category"))
            "my_list" -> myList(i.optString("id"), i.optBoolean("add", true))
            "open_title" -> openTitle(i.optString("id"), effects)
            "sports" -> sports(i.optString("day"), s)
            "follow_team" -> followTeam(i.optString("game_id"), i.optString("team"), i.optBoolean("follow", true))
            "radar" -> radar(i.optString("kind"))
            "playlists" -> playlists(s)
            "switch_playlist" -> switchPlaylist(i.optLong("playlist_id"))
            "refresh" -> refresh(i.optString("what"))
            "app_info" -> appInfo(s)
            "open_screen" -> openScreen(i.optString("screen"), effects, s)
            "play_recording" -> playRecording(i.optString("id"), effects)
            "play_title" -> playTitle(i.optString("id"), i.optBoolean("from_start", false), effects)
            "multi_view" -> multiView((i.optJSONArray("channel_ids") ?: JSONArray()).let { a -> (0 until a.length()).map { a.optLong(it) } }, effects)
            "organise" -> organise(i.optString("action"), i.optLong("channel_id"), i.optString("group"), i.optString("name"), s, effects)
            "channels_without_guide" -> channelsWithoutGuide()
            "find_guide_channels" -> findGuideChannels(i.optString("query"))
            "link_guide" -> linkGuide(i.optLong("channel_id"), i.optString("guide_id"), s, effects)
            "change_setting" -> changeSetting(i.optString("id"), i.opt("value")?.toString().orEmpty(), s, effects)
            "setting_details" -> settingDetails(i.optString("id"), s, effects)
            "playback_check" -> playbackCheck().also { if (Effect.OfferReport !in effects) effects += Effect.OfferReport }
            "send_report" -> sendReport(i.optString("what_happened"), effects)
            else -> return ToolResult(call.id, "No tool called ${call.name}", error = true)
        }
        return ToolResult(call.id, out)
    }

    private suspend fun playlistIds(): List<Long> {
        val active = graph.settings.settings.first().activePlaylistId
        val enabled = graph.playlists.playlists.first().filter { it.enabled }.map { it.id }
        return (listOfNotNull(active) + enabled).distinct()
    }

    private suspend fun search(query: String): String {
        if (query.isBlank()) return "Say what to search for."
        val ids = playlistIds()
        val first = ids.firstOrNull() ?: return "No playlist yet."
        val r = graph.channels.search(first, query, others = ids.drop(1))
        val now = clock()
        val names = graph.playlists.playlists.first().associate { it.id to it.name }
        val out = JSONObject()
        out.put("channels", JSONArray().apply { r.channels.take(8).forEach { put(channelJson(it, names, now)) } })
        out.put("on_now_and_soon", hits(r.programmes.take(8)))
        out.put("later_this_week", hits(r.later.take(8)))
        out.put("in_the_archive", hits(r.archive.take(6), replay = true))
        val q = query.trim()
        if (q.length >= 2 && graph.settings.settings.first().searchLibrary) {
            val titles = JSONArray()
            ids.forEach { pid ->
                graph.db.vod().findMovies(pid, q).take(5).forEach { titles.put(JSONObject().put("id", "movie:$pid:${it.streamId}").put("film", it.name)) }
                graph.db.vod().findSeries(pid, q).take(5).forEach { titles.put(JSONObject().put("id", "series:$pid:${it.seriesId}").put("series", it.name)) }
            }
            out.put("films_and_series", titles)
        }
        return out.toString()
    }

    private suspend fun channelJson(c: ChannelEntity, names: Map<Long, String>, now: Long): JSONObject {
        val onNow = c.epgRef?.let { ref -> graph.db.epg().programmesFor(listOf(ref), now, now + 1).firstOrNull() }
        return JSONObject().put("channel_id", c.id).put("name", c.name).apply {
            put("number", c.number)
            c.groupName?.let { put("group", it) }
            names[c.playlistId]?.let { put("playlist", it) }
            onNow?.let { put("on_now", "${it.title} (${time(it.startMs)}–${time(it.stopMs)})") }
        }
    }

    private fun hits(list: List<ProgrammeHit>, replay: Boolean = false): JSONArray = JSONArray().apply {
        list.forEach { h -> put(programmeJson(h.programme, h.channel).apply { if (replay) put("can_replay", true) }) }
    }

    private fun programmeJson(p: ProgrammeEntity, c: ChannelEntity): JSONObject = JSONObject()
        .put("title", p.title)
        .put("channel", c.name).put("channel_id", c.id)
        .put("when", "${day(p.startMs)} ${time(p.startMs)}–${time(p.stopMs)}")
        .put("start_ms", p.startMs)
        .apply {
            p.subtitle?.let { put("episode_title", it) }
            p.category?.let { put("category", it) }
            p.description?.let { put("about", it.take(160)) }
        }

    private suspend fun whatsOn(channelId: Long?): String {
        val now = clock()
        if (channelId != null) {
            val c = graph.db.channels().byId(channelId) ?: return "No channel $channelId."
            val ref = c.epgRef ?: return "${c.name} has no TV guide."
            val archiveDays = c.catchupDays?.takeIf { it > 0 } ?: if (c.catchupType != null || c.catchupSource != null) 7 else 0
            val from = if (archiveDays > 0) now - 12 * 3_600_000L else now
            val list = graph.db.epg().programmesFor(listOf(ref), from, now + 24 * 3_600_000L).take(14)
            return JSONObject().put("channel", c.name).put("channel_id", c.id).put("archive_days", archiveDays)
                .put("programmes", JSONArray().apply { list.forEach { put(programmeJson(it, c).apply { if (it.stopMs <= now && archiveDays > 0) put("can_replay", true); if (it.startMs <= now && it.stopMs > now) put("on_now", true) }) } })
                .toString()
        }
        val pid = playlistIds().firstOrNull() ?: return "No playlist yet."
        val favourites = graph.db.favorites().observeKeys(pid).first().toSet()
        val all = graph.db.channels().allInPlaylist(pid).filter { !it.hidden }
        val shown = (all.filter { it.stableKey in favourites }.ifEmpty { all }).take(20)
        val names = graph.playlists.playlists.first().associate { it.id to it.name }
        return JSONObject().put(if (favourites.isNotEmpty()) "favourites" else "first_channels", JSONArray().apply { shown.forEach { put(channelJson(it, names, now)) } }).toString()
    }

    private suspend fun play(channelId: Long, startMs: Long?, effects: MutableList<Effect>): String {
        val c = graph.db.channels().byId(channelId) ?: return "No channel $channelId."
        val now = clock()
        if (startMs != null && startMs < now - 60_000L) {
            val p = c.epgRef?.let { ref -> graph.db.epg().programmesFor(listOf(ref), startMs, startMs + 1).firstOrNull { it.startMs == startMs } }
                ?: return "No programme at that time on ${c.name}."
            if (p.stopMs <= now) {
                val playlist = graph.playlists.get(c.playlistId)
                val ok = withContext(Dispatchers.Main) { graph.player.playCatchup(c, playlist, p.title, p.startMs, p.stopMs) }
                if (!ok) return "${c.name} has no archive for \"${p.title}\"."
                effects += Effect.Go(Screen.Player)
                return "Playing \"${p.title}\" from the archive on ${c.name}."
            }
        }
        if (startMs != null && startMs > now + 60_000L) return "That programme hasn't started: offer a reminder or a recording instead."
        graph.openChannel.value = c.playlistId to c.stableKey
        effects += Effect.Played(c.name)
        return "Playing ${c.name}."
    }

    private suspend fun programmeAt(c: ChannelEntity, startMs: Long): ProgrammeEntity? =
        c.epgRef?.let { ref -> graph.db.epg().programmesFor(listOf(ref), startMs, startMs + 1).firstOrNull { it.startMs == startMs } }

    private suspend fun remind(channelId: Long, startMs: Long): String {
        val c = graph.db.channels().byId(channelId) ?: return "No channel $channelId."
        val p = programmeAt(c, startMs) ?: return "No programme at that time on ${c.name}."
        if (p.startMs <= clock()) return "\"${p.title}\" has already started."
        val key = Reminders.key(c.playlistId, c.stableKey, p.startMs)
        if (key in Reminders.keys(graph.settings.settings.first())) return "The reminder for \"${p.title}\" is already set."
        Reminders.toggle(context, graph.settings, c, p.title, p.startMs)
        return "Reminder set for \"${p.title}\" on ${c.name}, ${day(p.startMs)} ${time(p.startMs)}."
    }

    private suspend fun record(channelId: Long, startMs: Long?, s: AppSettings, everyEpisode: Boolean = false): String {
        if (!s.recordingAllowed) return "Recording is turned off (Settings › Recording › Allow recording)."
        val c = graph.db.channels().byId(channelId) ?: return "No channel $channelId."
        val now = clock()
        val p = if (startMs != null) programmeAt(c, startMs) else c.epgRef?.let { graph.db.epg().programmesFor(listOf(it), now, now + 1).firstOrNull() }
        p ?: return "No programme found to record on ${c.name}."
        if (everyEpisode) {
            val rule = app.tiviate.data.record.SeriesRecordings.Rule(c.playlistId, c.stableKey, p.title, skipRepeats = true)
            graph.settings.update { it.copy(seriesRecordings = it.seriesRecordings + rule.stored) }
            app.tiviate.data.record.SeriesRecordings.bookDue(context)
            return "Recording every \"${p.title}\" on ${c.name}, leaving out repeats."
        }
        if (p.stopMs <= now) return "\"${p.title}\" is over: it can be replayed from the archive instead, if the channel has one."
        app.tiviate.data.record.Recordings.schedule(context, c, p.title, maxOf(p.startMs, now), p.stopMs)
        return "Recording \"${p.title}\" on ${c.name} (${day(p.startMs)} ${time(p.startMs)}–${time(p.stopMs)})."
    }

    private fun openTitle(id: String, effects: MutableList<Effect>): String {
        val parts = id.split(':')
        val pid = parts.getOrNull(1)?.toLongOrNull()
        val item = parts.getOrNull(2)?.toLongOrNull()
        if (pid == null || item == null) return "Use an id from search, like movie:1:123."
        effects += Effect.Go(if (parts[0] == "series") Screen.SeriesDetails(pid, item) else Screen.MovieDetails(pid, item))
        return "Opening it."
    }

    private fun openScreen(name: String, effects: MutableList<Effect>, s: AppSettings): String {
        if (name == "who_is_watching") {
            if (!s.profiles) return "Profiles are off (Settings › Profiles)."
            graph.askProfile.value = true
            return "Asking who's watching."
        }
        val screen = when (name) {
            "guide" -> Screen.Guide
            "search" -> Screen.Search
            "sports" -> Screen.Sports
            "radar" -> Screen.Radar
            "movies_series" -> Screen.Library
            "recordings" -> Screen.Recordings
            "settings" -> Screen.Settings
            "multi_view" -> Screen.MultiView
            "fullscreen" -> Screen.Player
            else -> return "No screen called $name."
        }
        effects += Effect.Go(screen)
        return "Opening $name."
    }

    private suspend fun changeSetting(id: String, value: String, s: AppSettings, effects: MutableList<Effect>): String {
        val info = CATALOGUE.firstOrNull { it.id == id } ?: return "No setting $id. Pick one from the list."
        val where = where(info)
        if (info.change == null) {
            effects += Effect.ShowSetting(info.section, info.id, info.label)
            return "This one can't be changed from here: it's at $where. The viewer got a button that opens it."
        }
        if (!s.aiChangesSettings) {
            effects += Effect.ShowSetting(info.section, info.id, info.label)
            return "The viewer turned off settings changes by the assistant. Tell them it's at $where (they got an Open it button)."
        }
        if (locked(s)) {
            effects += Effect.ShowSetting(info.section, info.id, info.label)
            return "Settings are locked with a PIN: the viewer can change it at $where after entering the PIN (they got an Open it button)."
        }
        val from = current(info, s)
        val next = apply(info, s, value) ?: return "\"$value\" isn't a choice for ${info.label}. Choices: ${choicesText(info)}."
        val to = current(info, next)
        if (from == to) return "${info.label} is already ${shown(info, to)}."
        graph.settings.update { prev -> apply(info, prev, value) ?: prev }
        info.after?.let { runCatching { it(graph, context, graph.settings.settings.first()) } }
        effects += Effect.Changed(info.id, info.label, from, to)
        return "Changed ${info.label} from ${shown(info, from)} to ${shown(info, to)}. The viewer can undo it."
    }

    private fun settingDetails(id: String, s: AppSettings, effects: MutableList<Effect>): String {
        val info = CATALOGUE.firstOrNull { it.id == id } ?: return "No setting $id."
        effects += Effect.ShowSetting(info.section, info.id, info.label)
        return JSONObject().put("name", info.label).put("where", where(info)).apply {
            info.caption?.let { put("what_it_does", it) }
            if (info.change != null) {
                put("now", shown(info, current(info, s)))
                put("choices", choicesText(info))
            } else put("change", "open only: the viewer changes it there")
        }.put("button", "The viewer now has an Open it button for this setting.").toString()
    }

    private suspend fun playbackCheck(): String {
        val state = graph.player.engine.state.value
        val c = graph.player.current.value
        val lines = EventLog.text().lines().filter { it.isNotBlank() }
            .filter { l -> AREAS.any { "$it:" in l || " $it " in l } }
            .takeLast(40)
            .map(::withoutServers)
        return JSONObject()
            .put("channel", c?.name ?: "nothing playing")
            .put("playing", state.isPlaying).put("loading", state.isBuffering).put("paused", state.isPaused)
            .apply {
                state.issue?.let { put("problem", it.name) }
                state.error?.let { put("error", withoutServers(it)) }
                if (state.videoHeight > 0) put("picture", "${state.videoWidth}×${state.videoHeight}")
                state.audioLabel?.let { put("sound", it) }
                if (state.retrying > 0) put("reconnecting_attempt", state.retrying)
            }
            .put("recent_log", JSONArray(lines))
            .toString()
    }

    // ---- Live TV ------------------------------------------------------------------------------------------------

    private suspend fun playNumber(number: Int, effects: MutableList<Effect>): String {
        val pid = playlistIds().firstOrNull() ?: return "No playlist yet."
        val c = graph.db.channels().allInPlaylist(pid).firstOrNull { !it.hidden && it.number == number } ?: return "No channel number $number."
        graph.openChannel.value = c.playlistId to c.stableKey
        effects += Effect.Played(c.name)
        return "Playing ${c.name} (number $number)."
    }

    private fun previousChannel(effects: MutableList<Effect>): String {
        val c = graph.player.previous.value ?: return "No previous channel yet."
        graph.openChannel.value = c.playlistId to c.stableKey
        effects += Effect.Played(c.name)
        return "Back to ${c.name}."
    }

    private suspend fun favourite(channelId: Long, add: Boolean): String {
        val c = graph.db.channels().byId(channelId) ?: return "No channel $channelId."
        val now = c.stableKey in graph.db.favorites().observeKeys(c.playlistId).first()
        if (now == add) return if (add) "${c.name} is already a favourite." else "${c.name} isn't a favourite."
        graph.channels.toggleFavorite(c.playlistId, c.stableKey)
        return if (add) "Added ${c.name} to Favorites." else "Took ${c.name} out of Favorites."
    }

    private suspend fun groups(group: String): String {
        val pid = playlistIds().firstOrNull() ?: return "No playlist yet."
        val all = graph.db.channels().allInPlaylist(pid).filter { !it.hidden }
        if (group.isBlank()) {
            return JSONObject().put(
                "groups",
                JSONArray().apply {
                    all.groupBy { it.groupName ?: "" }.filterKeys { it.isNotEmpty() }.entries.take(80).forEach { (name, list) -> put("$name (${list.size})") }
                },
            ).toString()
        }
        val q = group.trim()
        val inGroup = all.filter { it.groupName.equals(q, true) }.ifEmpty { all.filter { it.groupName?.contains(q, true) == true } }
        if (inGroup.isEmpty()) return "No group called \"$q\". Call groups without a name for the list."
        val names = graph.playlists.playlists.first().associate { it.id to it.name }
        val now = clock()
        return JSONObject().put("group", inGroup.first().groupName).put("channels", inGroup.size)
            .put("first_channels", JSONArray().apply { inGroup.take(25).forEach { put(channelJson(it, names, now)) } }).toString()
    }

    /** The channel playing: pause, sound and subtitle tracks, the sleep timer, the programme from its start. */
    private suspend fun player(action: String, value: String, effects: MutableList<Effect>): String {
        val c = graph.player.current.value
        if (c == null && action != "sleep_timer") return "Nothing is playing."
        val now = clock()
        // The guide lookup before the player's thread: the database isn't read there.
        val onNow = c?.epgRef?.let { graph.db.epg().programmesFor(listOf(it), now, now + 1).firstOrNull() }
        val playlist = c?.let { graph.playlists.get(it.playlistId) }
        val sources = if (action == "next_source" && c != null && playlist != null) {
            listOf(app.tiviate.data.PlaylistChannel(c, playlist)) + runCatching { graph.channels.siblingSources(c) }.getOrDefault(emptyList())
        } else emptyList()
        return withContext(Dispatchers.Main) {
            val e = graph.player.engine
            when (action) {
                "pause" -> { if (!e.state.value.isPaused) e.togglePause(); "Paused." }
                "resume" -> { if (e.state.value.isPaused) e.togglePause(); "Playing again." }
                "tracks" -> JSONObject()
                    .put("sound", JSONArray(e.audioTracks().map { (if (it.selected) "* " else "") + it.label }))
                    .put("subtitles", JSONArray(e.textTracks().map { (if (it.selected) "* " else "") + it.label }))
                    .put("subtitle_offset_ms", e.subtitleOffsetMs)
                    .put("note", "* = on now").toString()
                "sound" -> pick(e.audioTracks(), value)?.let { t -> e.selectAudio(t); "Sound: ${t.label}." }
                    ?: "No sound track like \"$value\": ${e.audioTracks().joinToString { it.label }}."
                "subtitles" -> if (value.isBlank() || value.equals("off", true)) { e.selectText(null); "Subtitles off." } else {
                    pick(e.textTracks(), value)?.let { t -> e.selectText(t); "Subtitles: ${t.label}." }
                        ?: if (e.textTracks().isEmpty()) "This channel sends no subtitles." else "No subtitles like \"$value\": ${e.textTracks().joinToString { it.label }}."
                }
                "sleep_timer" -> {
                    val minutes = value.filter(Char::isDigit).toIntOrNull()?.takeIf { it > 0 }
                    graph.player.setSleepTimer(minutes)
                    if (minutes == null) "Sleep timer off." else app.tiviate.branded("Tiviate stops playing in $minutes minutes.")
                }
                "seek" -> {
                    val seconds = value.replace("+", "").trim().toDoubleOrNull() ?: return@withContext "Say how many seconds (negative to go back)."
                    if (e.seekInfo() == null) "This channel can't be skipped through (live, without rewind)." else { e.seekBy((seconds * 1000).toLong()); if (seconds < 0) "Back ${-seconds.toInt()} s." else "Forward ${seconds.toInt()} s." }
                }
                "speed" -> {
                    val x = value.replace("x", "").replace("×", "").trim().toFloatOrNull()?.coerceIn(0.5f, 2f) ?: return@withContext "Say a speed from 0.5 to 2."
                    if (graph.player.catchup.value == null && e.seekInfo()?.live != false) "Live channels always play at normal speed; films and archive programmes can change it."
                    else { e.setSpeed(x); "Speed ${x}×." }
                }
                "reload" -> { graph.player.retry(); "Reloading ${c?.name}." }
                "pip" -> { effects += Effect.Pip; "Picture-in-picture." }
                "other_player" -> {
                    val served = graph.player.playingFrom.value?.channel ?: c!!
                    if (app.tiviate.player.ExternalPlayer.open(context, served.streamUrl, served.name)) "Opened ${served.name} in the other player." else "No other video player is installed."
                }
                "next_source" -> {
                    if (sources.size < 2) return@withContext "${c?.name} has only one link."
                    val playing = graph.player.playingFrom.value?.channel?.id ?: c?.id
                    val i = sources.indexOfFirst { it.channel.id == playing }.coerceAtLeast(0)
                    val next = sources[(i + 1) % sources.size]
                    graph.player.playSource(next)
                    "Playing link ${(i + 1) % sources.size + 1} of ${sources.size} (${next.playlist.name})."
                }
                "restart" -> when {
                    onNow == null -> "No guide programme on ${c?.name} to start over."
                    !graph.player.playCatchup(c!!, playlist, onNow.title, onNow.startMs, onNow.stopMs) -> "${c.name} has no archive, so \"${onNow.title}\" can't start over."
                    else -> { effects += Effect.Go(Screen.Player); "\"${onNow.title}\" from its start." }
                }
                else -> "No player action $action."
            }
        }
    }

    /** Read or adjust subtitle sync (per-channel, per-VOD title, or global). */
    internal suspend fun subtitleSync(offsetMs: Int?, deltaMs: Int?, scope: String?, s: AppSettings): String {
        val c = graph.player.current.value
        val vod = graph.player.isVodActive
        val chKey = c?.let { "${it.playlistId}:${it.stableKey}" }
        val active = when {
            vod -> graph.player.currentVodSubtitleOffsetMs ?: s.subtitleOffsetMs
            chKey != null -> s.subtitleOffsetFor(chKey)
            else -> s.subtitleOffsetMs
        }
        val activeScope = when {
            vod && graph.player.currentVodSubtitleOffsetMs != null -> "vod"
            chKey != null && chKey in s.channelSubtitleOffsets -> "channel"
            else -> "all"
        }
        if (offsetMs == null && deltaMs == null) {
            return JSONObject()
                .put("active_offset_ms", active)
                .put("global_offset_ms", s.subtitleOffsetMs)
                .put("scope", activeScope)
                .apply { c?.let { put("channel", it.name) } }
                .put("label", app.tiviate.ui.player.subtitleSyncDeltaLabel(active))
                .toString()
        }
        val targetScope = scope?.lowercase(Locale.ROOT) ?: "current"
        if (targetScope != "current" && targetScope != "all") {
            return "Invalid scope \"$scope\" (use \"current\" or \"all\")."
        }
        val limit = app.tiviate.ui.player.SUBTITLE_SYNC_LIMIT_MS.toLong()
        val next = (offsetMs?.toLong() ?: (active.toLong() + deltaMs!!.toLong())).coerceIn(-limit, limit).toInt()
        if (targetScope == "all") {
            if (!s.aiChangesSettings) return "The viewer turned off settings changes by the assistant."
            if (locked(s)) return "Settings are locked with a PIN."
            if (vod) {
                graph.player.currentVodTitleRef?.let { (pid, titleKey) ->
                    graph.library.updatePref(pid, titleKey) { it.copy(subtitleOffsetMs = null) }
                }
                withContext(Dispatchers.Main) { graph.player.setVodSubtitleOffset(null) }
            }
            graph.settings.update { cur ->
                cur.copy(
                    subtitleOffsetMs = next,
                    channelSubtitleOffsets = if (chKey != null) cur.channelSubtitleOffsets - chKey else cur.channelSubtitleOffsets,
                )
            }
            withContext(Dispatchers.Main) { graph.player.engine.setSubtitleOffsetMs(next) }
            return JSONObject()
                .put("active_offset_ms", next)
                .put("global_offset_ms", next)
                .put("scope", "all")
                .put("label", app.tiviate.ui.player.subtitleSyncDeltaLabel(next))
                .toString()
        }
        // scope == "current"
        if (vod) {
            withContext(Dispatchers.Main) { graph.player.setVodSubtitleOffset(next) }
            graph.player.currentVodTitleRef?.let { (pid, titleKey) ->
                graph.library.updatePref(pid, titleKey) { it.copy(subtitleOffsetMs = next) }
            }
            return JSONObject()
                .put("active_offset_ms", next)
                .put("global_offset_ms", s.subtitleOffsetMs)
                .put("scope", "vod")
                .put("label", app.tiviate.ui.player.subtitleSyncDeltaLabel(next))
                .toString()
        }
        if (c == null || chKey == null) {
            return "Nothing is playing. Pass scope=\"all\" to change the default for all channels."
        }
        graph.settings.update { cur ->
            cur.copy(
                channelSubtitleOffsets = if (next == cur.subtitleOffsetMs) cur.channelSubtitleOffsets - chKey
                else cur.channelSubtitleOffsets + (chKey to next),
            )
        }
        withContext(Dispatchers.Main) { graph.player.engine.setSubtitleOffsetMs(next) }
        return JSONObject()
            .put("active_offset_ms", next)
            .put("global_offset_ms", s.subtitleOffsetMs)
            .put("scope", "channel")
            .put("channel", c.name)
            .put("label", app.tiviate.ui.player.subtitleSyncDeltaLabel(next))
            .toString()
    }

    private fun pick(tracks: List<app.tiviate.player.TrackOption>, wanted: String): app.tiviate.player.TrackOption? {
        val w = wanted.trim().lowercase()
        if (w.isEmpty()) return null
        return tracks.firstOrNull { it.label.lowercase() == w || it.language?.lowercase() == w }
            ?: tracks.firstOrNull { t -> t.label.lowercase().contains(w) || t.language?.let { w.startsWith(it.lowercase()) } == true }
            ?: java.util.Locale.getAvailableLocales().firstOrNull { it.getDisplayLanguage(java.util.Locale.ENGLISH).equals(w, true) }?.language
                ?.let { code -> tracks.firstOrNull { it.language?.lowercase()?.startsWith(code) == true } }
    }

    // ---- Recordings and reminders ---------------------------------------------------------------------------------

    private suspend fun recordingsAndReminders(s: AppSettings): String {
        val recordings = graph.db.recordings().observeAll().first().take(20)
        val reminders = Reminders.all(s).filter { it.startMs > clock() }.take(20)
        return JSONObject()
            .put(
                "recordings",
                JSONArray().apply {
                    recordings.forEach { r -> put(JSONObject().put("id", r.id.toString()).put("title", r.title).put("channel", r.channelName).put("when", "${day(r.startMs)} ${time(r.startMs)}–${time(r.stopMs)}").put("status", r.status)) }
                },
            )
            .put("reminders", JSONArray().apply { reminders.forEach { r -> put(JSONObject().put("id", r.key).put("title", r.title).put("channel", r.channelName).put("when", "${day(r.startMs)} ${time(r.startMs)}")) } })
            .put("series_recordings", JSONArray(s.seriesRecordings.mapNotNull { app.tiviate.data.record.SeriesRecordings.Rule.parse(it)?.title }))
            .toString()
    }

    /** Only what hasn't started: a recording that is running or done holds a file, and the assistant deletes nothing. */
    private suspend fun cancel(kind: String, id: String, s: AppSettings): String = when (kind) {
        "recording" -> {
            val r = id.toLongOrNull()?.let { graph.db.recordings().get(it) }
            when {
                r == null -> "No recording $id."
                r.status != app.tiviate.data.db.RecordingStatus.SCHEDULED -> "\"${r.title}\" has started or is done: the viewer can stop or delete it in Recordings."
                else -> { app.tiviate.data.record.Recordings.delete(context, r.id); "Cancelled the recording of \"${r.title}\"." }
            }
        }
        "reminder" -> Reminders.all(s).firstOrNull { it.key == id }?.let { r ->
            Reminders.cancel(context, graph.settings, r)
            "Cancelled the reminder for \"${r.title}\"."
        } ?: "No reminder $id."
        else -> "kind is recording or reminder."
    }

    // ---- Movies & Series ------------------------------------------------------------------------------------------

    private suspend fun libraryPlaylist(): Long? = graph.db.vod().libraryPlaylist(graph.settings.settings.first().activePlaylistId ?: 0).first()

    private suspend fun library(list: String, kind: String, category: String): String {
        val pid = libraryPlaylist() ?: return "None of the playlists has films or series."
        val series = kind == "series"
        val out = JSONArray()
        fun movie(m: app.tiviate.data.db.MovieEntity) {
            out.put(JSONObject().put("id", "movie:$pid:${m.streamId}").put("film", m.name).apply { m.category?.let { put("category", it) }; m.rating?.let { put("rating", it) } })
        }
        fun show(x: app.tiviate.data.db.SeriesEntity) {
            out.put(JSONObject().put("id", "series:$pid:${x.seriesId}").put("series", x.name).apply { x.category?.let { put("category", it) } })
        }
        when (list) {
            "continue_watching" -> graph.db.vod().continueWatching(pid, clock() - 30L * 86_400_000L).first().take(15).forEach { w ->
                val id = w.seriesId?.let { "series:$pid:$it" } ?: "movie:$pid:${w.itemKey.substringAfter(':')}"
                out.put(JSONObject().put("id", id).put("title", w.title).put("watched", if (w.durationMs > 0) "${w.positionMs * 100 / w.durationMs}%" else "started"))
            }
            "my_list" -> {
                graph.db.vod().markedMovies(pid, app.tiviate.data.LibraryRepository.MY_LIST).first().take(20).forEach(::movie)
                graph.db.vod().markedSeries(pid, app.tiviate.data.LibraryRepository.MY_LIST).first().take(20).forEach(::show)
            }
            "recently_added" -> graph.db.vod().recentMovies(pid, 15).first().forEach(::movie)
            "categories" -> (if (series) graph.db.vod().seriesCategories(pid) else graph.db.vod().movieCategories(pid)).first().take(80).forEach { out.put(it.name) }
            "category" -> if (series) graph.db.vod().seriesIn(pid, category.ifBlank { null }, 20).first().forEach(::show) else graph.db.vod().moviesIn(pid, category.ifBlank { null }, 20).first().forEach(::movie)
            else -> return "list is one of continue_watching, my_list, recently_added, categories, category."
        }
        return JSONObject().put(list, out).toString()
    }

    private suspend fun myList(id: String, add: Boolean): String {
        val parts = id.split(':')
        val pid = parts.getOrNull(1)?.toLongOrNull() ?: return "Use an id like movie:1:123."
        val key = "${parts[0]}:${parts.getOrNull(2)}"
        val marked = graph.db.vod().isMarked(pid, key, app.tiviate.data.LibraryRepository.MY_LIST).first()
        if (marked == add) return if (add) "Already on My list." else "It isn't on My list."
        graph.library.toggleMark(pid, key, app.tiviate.data.LibraryRepository.MY_LIST)
        return if (add) "Added to My list." else "Taken off My list."
    }

    // ---- Sports and Radar -----------------------------------------------------------------------------------------

    private suspend fun sports(dayName: String, s: AppSettings): String {
        val pid = playlistIds().firstOrNull()
        if (s.sports.sportsScores) {
            val day = app.tiviate.data.SportsDay.entries.firstOrNull { it.name.equals(dayName, true) } ?: app.tiviate.data.SportsDay.TODAY
            val board = graph.scores.board(pid, day) ?: return "Scores couldn't be loaded."
            val games = (board.mine + board.leagues.flatMap { it.second }).distinctBy { it.game.id }.take(25)
            return JSONObject().put("day", day.name.lowercase()).put("games", JSONArray().apply { games.forEach { b -> put(gameJson(b)) } }).toString()
        }
        pid ?: return "No playlist yet."
        val now = graph.channels.sports(pid)
        return JSONObject()
            .put("note", "From the TV guide only: live scores are off (Settings › Sports, scores and fixtures).")
            .put("on_now", JSONArray().apply { now.onNow.take(10).forEach { g -> put(programmeJson(g.programme, g.channels.first())) } })
            .put("later", JSONArray().apply { now.later.take(10).forEach { g -> put(programmeJson(g.programme, g.channels.first())) } })
            .toString()
    }

    private fun gameJson(b: app.tiviate.data.BoardGame): JSONObject {
        val g = b.game
        return JSONObject().put("game_id", g.id).put("league", b.league.name).put("game", g.title)
            .put("when", if (g.timeValid) "${day(g.startMs)} ${time(g.startMs)}" else "${day(g.startMs)}, time not set")
            .apply {
                g.status?.let { put("status", it) }
                if (g.home?.score != null || g.away?.score != null) put("score", "${g.home?.short ?: g.home?.name} ${g.home?.score ?: "-"} – ${g.away?.score ?: "-"} ${g.away?.short ?: g.away?.name}")
                if (b.followed.isNotEmpty()) put("followed_team", true)
                put("channels", JSONArray().apply { b.channels.take(3).forEach { ch -> put(JSONObject().put("channel_id", ch.channel.id).put("name", ch.channel.name).put("sure", ch.seen == app.tiviate.core.match.Seen.SURE)) } })
            }
    }

    private suspend fun followTeam(gameId: String, team: String, follow: Boolean): String {
        val pid = playlistIds().firstOrNull()
        val game = app.tiviate.data.SportsDay.entries.firstNotNullOfOrNull { d ->
            graph.scores.board(pid, d)?.let { (it.mine + it.leagues.flatMap { l -> l.second }).firstOrNull { b -> b.game.id == gameId } }
        } ?: return "No game $gameId (live scores must be on)."
        val side = listOfNotNull(game.game.home, game.game.away).firstOrNull { it.name.contains(team, true) || it.short.equals(team, true) || it.names.any { n -> n.equals(team, true) } }
            ?: return "\"$team\" doesn't play in that game."
        val following = side.id != null && side.id in game.followed
        if (following == follow) return if (follow) "Already following ${side.name}." else "Not following ${side.name}."
        graph.scores.toggleFollow(game.game, side)
        return if (follow) "Following ${side.name}: their games come first in Sports." else "Stopped following ${side.name}."
    }

    private suspend fun radar(kindName: String): String {
        val pid = playlistIds().firstOrNull() ?: return "No playlist yet."
        val kind = app.tiviate.core.match.ProgrammeKind.entries.firstOrNull { it.name.equals(kindName, true) }
        val r = graph.channels.radar(pid, kind)
        return JSONObject().put("just_started", hits(r.started.take(10))).put("starting_soon", hits(r.soon.take(10))).toString()
    }

    // ---- Playlists and the app ------------------------------------------------------------------------------------

    private suspend fun playlists(s: AppSettings): String {
        val list = graph.playlists.playlists.first()
        val out = JSONArray()
        list.forEach { p ->
            val o = JSONObject().put("playlist_id", p.id).put("name", p.name).put("type", p.type.name).put("on", p.enabled).put("active", p.id == s.activePlaylistId)
            if (p.type == app.tiviate.data.db.PlaylistType.XTREAM || p.type == app.tiviate.data.db.PlaylistType.M3U_URL) {
                runCatching { kotlinx.coroutines.withTimeout(8_000) { graph.playlists.xtreamAccount(p.id) } }.getOrNull()?.let { a ->
                    a.expiresAtMs?.let { o.put("account_expires", SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH).format(Date(it))) }
                    a.maxConnections?.let { o.put("connections", "${a.activeConnections ?: 0} of $it in use") }
                }
            }
            out.put(o)
        }
        return JSONObject().put("playlists", out).toString()
    }

    private suspend fun switchPlaylist(id: Long): String {
        val p = graph.playlists.get(id) ?: return "No playlist $id."
        if (!p.enabled) return "${p.name} is turned off (Settings › Playlists)."
        if (!graph.player.unlocked.value && app.tiviate.data.Parental.playlistLocked(graph.settings.latest, id)) return "${p.name} is locked with the PIN: switch to it on the TV."
        graph.settings.update { it.copy(activePlaylistId = id, lastChannelKey = null, lastGroup = null) }
        return "Switched to ${p.name}."
    }

    private suspend fun refresh(what: String): String {
        val pid = playlistIds().firstOrNull() ?: return "No playlist yet."
        graph.appScope.launch {
            runCatching { if (what == "guide") graph.playlists.refreshGuide(pid) else graph.playlists.syncAll() }
        }
        return if (what == "guide") "Updating the TV guide: it takes a minute or two." else "Updating the playlists and their guides: it takes a minute or two."
    }

    private suspend fun appInfo(s: AppSettings): String {
        val version = app.tiviate.BuildConfig.VERSION_NAME
        val latest = runCatching { kotlinx.coroutines.withTimeout(8_000) { app.tiviate.data.update.UpdateChecker.latest(graph.http, s.testBuilds) } }.getOrNull()
        return JSONObject().put("version", version).apply {
            if (latest != null) put("update", if (app.tiviate.data.update.UpdateChecker.isNewer(latest.version, version, s.testBuilds)) "Version ${latest.version} is out: Settings › About › Check for updates" else "This is the latest version")
        }.toString()
    }

    // ---- Batch 1 (owner, 21 Dec): recordings, films, multi-view, organising, guide matching ------------------------

    private suspend fun playRecording(id: String, effects: MutableList<Effect>): String {
        val r = id.toLongOrNull()?.let { graph.db.recordings().get(it) } ?: return "No recording $id."
        val path = r.path?.takeIf { r.status == app.tiviate.data.db.RecordingStatus.DONE || r.status == app.tiviate.data.db.RecordingStatus.RECORDING }
            ?: return "\"${r.title}\" has no file to play yet (${r.status})."
        effects += Effect.Go(Screen.VodPlayer(app.tiviate.data.VodPlay(r.playlistId, "recording:${r.id}", "${r.title} · ${r.channelName}", null, app.tiviate.data.record.Recordings.playUrl(path))))
        return "Playing the recording of \"${r.title}\"."
    }

    /** A film plays (from where the viewer stopped, unless [fromStart]); a series plays its next or unfinished episode when Continue watching knows it, else its page opens. */
    private suspend fun playTitle(id: String, fromStart: Boolean, effects: MutableList<Effect>): String {
        val parts = id.split(':')
        val pid = parts.getOrNull(1)?.toLongOrNull()
        val item = parts.getOrNull(2)?.toLongOrNull()
        if (pid == null || item == null) return "Use an id from search or library, like movie:1:123."
        val playlist = graph.playlists.get(pid) ?: return "No playlist $pid."
        if (parts[0] == "movie") {
            val m = graph.db.vod().movie(pid, item) ?: return "No film $id."
            val at = if (fromStart) 0L else graph.db.vod().progress(pid, "movie:$item")?.takeIf { !it.finished }?.positionMs ?: 0L
            effects += Effect.Go(Screen.VodPlayer(graph.library.moviePlay(playlist, m, at)))
            return if (at > 0) "Playing \"${m.name}\" from where you stopped." else "Playing \"${m.name}\"."
        }
        val resume = graph.library.continueWatching(pid, early = false).first().firstOrNull { it.progress.seriesId == item }
        resume?.next?.let { next ->
            effects += Effect.Go(Screen.VodPlayer(next))
            return "Playing the next episode: ${next.title}."
        }
        effects += Effect.Go(Screen.SeriesDetails(pid, item))
        return if (resume != null) "Opening the series: Resume is the first button." else "Opening the series: pick a season and an episode there."
    }

    private suspend fun multiView(ids: List<Long>, effects: MutableList<Effect>): String {
        val channels = ids.distinct().take(4).mapNotNull { graph.db.channels().byId(it) }
        if (channels.isEmpty()) return "No channels: use channel_id values from search."
        graph.multiViewChannels.value = channels
        effects += Effect.Go(Screen.MultiView)
        return "Multi-view with ${channels.joinToString { it.name }} (as many as the account's connections allow)."
    }

    private fun locked(s: AppSettings) = s.lockSettings && s.pinHash != null && !graph.player.unlocked.value

    private suspend fun organise(action: String, channelId: Long, group: String, name: String, s: AppSettings, effects: MutableList<Effect>): String {
        if (locked(s)) return "Settings are locked with a PIN: the viewer can do this by holding OK on the channel or group after entering the PIN."
        val pid = playlistIds().firstOrNull() ?: return "No playlist yet."
        return when (action) {
            "hide_channel", "show_channel" -> {
                val c = graph.db.channels().byId(channelId) ?: return "No channel $channelId."
                val hide = action == "hide_channel"
                if (c.hidden == hide) return if (hide) "${c.name} is already hidden." else "${c.name} isn't hidden."
                graph.channels.setHidden(c.playlistId, listOf(c.stableKey), hide)
                effects += undoable(if (hide) "Hidden: ${c.name}" else "Shown: ${c.name}") { graph.channels.setHidden(c.playlistId, listOf(c.stableKey), !hide) }
                if (hide) "Hid ${c.name}. It's back with Undo, or in Settings › Appearance › Manage visibility." else "${c.name} shows again."
            }
            "rename_channel" -> {
                val c = graph.db.channels().byId(channelId) ?: return "No channel $channelId."
                if (name.isBlank()) return "Say the new name."
                graph.channels.renameChannel(c, name)
                effects += undoable("Renamed: ${c.name}") { graph.db.channels().byId(c.id)?.let { now -> graph.channels.renameChannel(now, c.name) } }
                "Renamed ${c.name} to ${name.trim()}."
            }
            "hide_group", "show_group" -> {
                if (group.isBlank()) return "Say which group."
                val hide = action == "hide_group"
                graph.channels.setGroupHidden(pid, group, hide)
                effects += undoable(if (hide) "Hidden: $group" else "Shown: $group") { graph.channels.setGroupHidden(pid, group, !hide) }
                if (hide) "Hid the group $group." else "The group $group shows again."
            }
            "rename_group" -> {
                if (group.isBlank() || name.isBlank()) return "Say the group and its new name."
                graph.channels.renameGroup(pid, group, name.trim())
                effects += undoable("Renamed: $group") { graph.channels.renameGroup(pid, group, null) }
                "Renamed the group $group to ${name.trim()}."
            }
            else -> "action is hide_channel, show_channel, rename_channel, hide_group, show_group or rename_group."
        }
    }

    private suspend fun channelsWithoutGuide(): String {
        val pid = playlistIds().firstOrNull() ?: return "No playlist yet."
        val list = graph.db.channels().withoutGuide(pid)
        return JSONObject().put("count", list.size).put("channels", JSONArray().apply { list.take(40).forEach { put(JSONObject().put("channel_id", it.id).put("name", it.name).apply { it.groupName?.let { g -> put("group", g) } }) } }).toString()
    }

    private suspend fun findGuideChannels(query: String): String {
        val pid = playlistIds().firstOrNull() ?: return "No playlist yet."
        val found = graph.channels.guideChannels(pid, query).take(15)
        return JSONObject().put("guide_channels", JSONArray().apply { found.forEach { put(JSONObject().put("guide_id", it.ref).put("name", it.name).put("xmltv_id", it.xmltvId).put("guide", it.sourceName)) } }).toString()
    }

    private suspend fun linkGuide(channelId: Long, guideId: String, s: AppSettings, effects: MutableList<Effect>): String {
        if (locked(s)) return "Settings are locked with a PIN: the viewer can assign the guide by holding OK on the channel after entering the PIN."
        val c = graph.db.channels().byId(channelId) ?: return "No channel $channelId."
        val before = c.epgOverride
        if (guideId == "none") graph.channels.noGuide(c) else graph.channels.assignGuide(c, guideId)
        effects += undoable("Guide: ${c.name}") { graph.db.channels().byId(c.id)?.let { graph.channels.assignGuide(it, before) } }
        val now = clock()
        val first = graph.db.epg().programmesFor(listOf(guideId), now, now + 1).firstOrNull()
        return if (guideId == "none") "${c.name} now shows no guide." else "Linked ${c.name} to that guide" + (first?.let { ": on now, \"${it.title}\"." } ?: ".")
    }

    private var undoIds = 0
    private fun undoable(label: String, undo: suspend () -> Unit) = Effect.Undoable(++undoIds, label, undo)

    /** A report to the developer (Settings → About sends the same): the viewer's words, Tiviate's log, versions and device. */
    private suspend fun sendReport(whatHappened: String, effects: MutableList<Effect>): String {
        if (!app.tiviate.data.Reports.available) return "Reports can't be sent from this version: the viewer can use Settings › About › Send logs."
        val n = app.tiviate.data.Reports.send(context, graph.http, "report", "[Ask Tiviate] " + whatHappened.trim().take(1_000))
        effects += Effect.ReportSent(n)
        return "Sent as report number $n. Tell the viewer the number, so they can mention it when they write about the problem."
    }

    // ---- Settings helpers --------------------------------------------------------------------------------------

    /** Where a setting is, as the viewer's screen says it (their language). */
    private fun where(info: SettingInfo) = listOfNotNull("Settings", info.section, info.heading, info.label).joinToString(" › ") { app.tiviate.ui.t(it) }

    private fun current(info: SettingInfo, s: AppSettings): String = when (val c = info.change) {
        is Change.Switch -> if (c.get(s)) "on" else "off"
        is Change.Choice -> c.get(s)
        null -> ""
    }

    private fun shown(info: SettingInfo, value: String): String =
        (info.change as? Change.Choice)?.choices?.firstOrNull { it.first == value }?.second ?: value

    private fun choicesText(info: SettingInfo): String = when (val c = info.change) {
        is Change.Switch -> "on, off"
        is Change.Choice -> c.choices.joinToString(", ") { (v, label) -> if (v == label) v else "$v ($label)" }
        null -> "none"
    }

    companion object {
        private const val BUSY_RETRY_MS = 3_000L
        private const val MODEL_TRIES = 3
        private const val MAX_ROUNDS = 8
        private const val MAX_KEPT_TURNS = 30
        /** A longer conversation isn't carried on after a restart (its turns still show): each question would cost more. */
        private const val MAX_KEPT_MESSAGES = 120
        private val AREAS = listOf("Player", "Stalker", "Playlist", "Guide", "Report")

        /** Hosts and addresses out of a log line: the AI needs what happened, not where the viewer's server is. */
        internal fun withoutServers(line: String): String = line
            .replace(Regex("""https?://[^\s/]+"""), "http://server")
            .replace(Regex("""\b\d{1,3}(\.\d{1,3}){3}(:\d+)?\b"""), "server")
            .replace(Regex("""\b[\w-]+(\.[\w-]+)+:\d{2,5}\b"""), "server")

        /** The value [value] for [info], or null when it isn't one of its choices; also takes the English names ("Large"). */
        internal fun apply(info: SettingInfo, s: AppSettings, value: String): AppSettings? {
            val v = value.trim()
            return when (val c = info.change) {
                is Change.Switch -> when (v.lowercase()) {
                    "on", "true", "yes", "1" -> c.set(s, true)
                    "off", "false", "no", "0" -> c.set(s, false)
                    else -> null
                }
                is Change.Choice -> c.choices.firstOrNull { it.first.equals(v, true) || it.second.equals(v, true) }?.let { c.set(s, it.first) }
                null -> null
            }
        }

        private val day = SimpleDateFormat("EEE d MMM", Locale.ENGLISH)
        private val hm = SimpleDateFormat("HH:mm", Locale.ENGLISH)
        internal fun time(ms: Long): String = synchronized(hm) { hm.format(Date(ms)) }
        internal fun day(ms: Long): String {
            val today = Calendar.getInstance()
            val then = Calendar.getInstance().apply { timeInMillis = ms }
            return if (today.get(Calendar.YEAR) == then.get(Calendar.YEAR) && today.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)) "today"
            else synchronized(day) { day.format(Date(ms)) }
        }

        internal val TOOLS: List<AiTool> = listOf(
            tool("search", "Find channels, programmes (on now, later this week, and in the archive) and films or series by name. Use it before playing, recording or reminding.", "query" to "string:Words to look for: a channel, programme, team, film or series name"),
            tool("whats_on", "What is on. With channel_id: that channel's programmes from earlier today (if it has an archive) to tomorrow. Without: what's on now on the viewer's favourite channels (or the first channels).", "channel_id" to "integer?:A channel_id from search"),
            tool("play", "Play a channel live (by channel_id, or by its number); with start_ms of a programme that has ended and can_replay, play that programme from the archive. Tiviate then shows it fullscreen.", "channel_id" to "integer?:The channel_id", "number" to "integer?:The channel's number in the list", "start_ms" to "integer?:start_ms of an archive programme"),
            tool("previous_channel", "Go back to the channel watched before this one."),
            tool("favourite", "Add a channel to Favorites, or take it out.", "channel_id" to "integer:The channel_id", "add" to "boolean:true to add, false to remove"),
            tool("groups", "Without group: the playlist's groups with their channel counts. With group: that group's channels and what's on them.", "group" to "string?:A group name"),
            tool("player", "Control what's playing: pause, resume, tracks (lists sound and subtitle tracks), sound (pick a sound track by language or name), subtitles (a language or name, or off), sleep_timer (minutes, or off), restart (the programme on now from its start, from the archive), seek (seconds, negative = back), speed (0.5 to 2, films and archive only), reload, pip (picture-in-picture), other_player (open it in VLC or another installed player), next_source (try the channel's next link).", "action" to "enum:pause,resume,tracks,sound,subtitles,sleep_timer,restart,seek,speed,reload,pip,other_player,next_source:What to do", "value" to "string?:The language, track name, minutes, seconds or speed"),
            tool("subtitle_sync", "Read or adjust subtitle sync in milliseconds (positive = subtitles later, negative = subtitles earlier, 0 = reset). With no offset_ms or delta_ms, returns the current sync. Applies to the current channel/title by default, or all channels when scope=all.", "offset_ms" to "integer?:Exact subtitle offset in ms (0 resets)", "delta_ms" to "integer?:Relative shift in ms to add to the current offset (e.g. 500 or -200)", "scope" to "enum?:current,all:Whether to apply to the current channel/title (default) or all channels"),
            tool("play_recording", "Play a recording (ids from recordings_and_reminders).", "id" to "string:The recording's id"),
            tool("play_title", "Play a film (from where the viewer stopped, unless from_start) or a series' next or unfinished episode; a series without one opens its page.", "id" to "string:An id like movie:1:123 or series:1:45", "from_start" to "boolean?:Start the film from the beginning"),
            tool("multi_view", "Watch up to four channels at once in multi-view.", "channel_ids" to "integer[]:The channel_id of each, the one heard first"),
            tool("organise", "Hide or show a channel or a group, or rename one (each with Undo).", "action" to "enum:hide_channel,show_channel,rename_channel,hide_group,show_group,rename_group:What to do", "channel_id" to "integer?:For a channel", "group" to "string?:For a group: its name", "name" to "string?:The new name"),
            tool("channels_without_guide", "The channels that have no TV guide."),
            tool("find_guide_channels", "Guide channels whose name or id has the words, to link a channel to (for channels without a guide or with the wrong one).", "query" to "string:Words of the channel's name"),
            tool("link_guide", "Give a channel the guide of a guide channel (guide_id from find_guide_channels), or none for no guide (with Undo).", "channel_id" to "integer:The channel", "guide_id" to "string:A guide_id, or none"),
            tool("remind", "Set a reminder for a programme that hasn't started.", "channel_id" to "integer:The channel_id", "start_ms" to "integer:The programme's start_ms"),
            tool("record", "Record a programme on now or later (without start_ms: the one on now); every_episode records each airing of that show on that channel, without repeats.", "channel_id" to "integer:The channel_id", "start_ms" to "integer?:The programme's start_ms", "every_episode" to "boolean?:Record the whole series"),
            tool("recordings_and_reminders", "The recordings (scheduled, running and done), the reminders to come and the series being recorded."),
            tool("cancel", "Cancel a recording that hasn't started, or a reminder (ids from recordings_and_reminders). Never deletes recordings that ran.", "kind" to "enum:recording,reminder:Which", "id" to "string:Its id"),
            tool("library", "Movies & Series: continue_watching, my_list, recently_added, categories (with kind), or category (the titles in one, with kind and category).", "list" to "enum:continue_watching,my_list,recently_added,categories,category:Which list", "kind" to "enum:movies,series:Films or series (default films)", "category" to "string?:A category name, for list=category"),
            tool("my_list", "Add a film or series to My list, or take it off.", "id" to "string:An id like movie:1:123 or series:1:45", "add" to "boolean:true to add, false to remove"),
            tool("open_title", "Open the page of a film or series (the viewer presses Play or picks an episode there).", "id" to "string:An id from search or library, like movie:1:123 or series:1:45"),
            tool("sports", "Games: with live scores on, the day's games of the viewer's leagues and teams with scores and the channels showing them; otherwise the games on now and later from the TV guide.", "day" to "enum:yesterday,today,tomorrow:Which day (default today)"),
            tool("follow_team", "Follow a team (its games come first in Sports, goal alerts), or stop following it. Needs a game_id from sports.", "game_id" to "string:A game_id from sports", "team" to "string:The team's name", "follow" to "boolean:true to follow, false to stop"),
            tool("radar", "What started in the last half hour and what starts in the next two hours, across the channels, optionally of one kind.", "kind" to "enum:all,sports,movies,series,news,kids,documentaries:Which kind"),
            tool("playlists", "The viewer's playlists (which is active), and for Xtream accounts when they expire and how many connections are in use."),
            tool("switch_playlist", "Make another playlist the active one.", "playlist_id" to "integer:A playlist_id from playlists"),
            tool("refresh", "Update the playlists (and their guides), or only the TV guide, now.", "what" to "enum:playlists,guide:What to update"),
            tool("app_info", "Tiviate's version and whether a newer one is out."),
            tool("open_screen", "Open one of Tiviate's screens; who_is_watching asks which profile is watching.", "screen" to "enum:guide,search,sports,radar,movies_series,recordings,settings,multi_view,fullscreen,who_is_watching:Which screen"),
            tool("change_setting", "Change a setting from the settings list. value: on or off for switches, else one of its choices.", "id" to "string:The setting's id", "value" to "string:The new value"),
            tool("setting_details", "What a setting does, its current value and choices. It also gives the viewer an Open it button for that setting, so use it when explaining where something is.", "id" to "string:The setting's id"),
            tool("playback_check", "What is playing now and Tiviate's recent player and playlist log, to explain why a channel won't play, stops or stutters."),
            tool("send_report", "Send a report to Tiviate's developer: the viewer's description and Tiviate's recent log. Only when the viewer asks for a report to be sent.", "what_happened" to "string:What the viewer says happened, and what you found, in a few sentences"),
        )

        /** [props]: name to "type[?]:description", "?" = optional; "enum:a,b:description" for a fixed set. */
        internal fun tool(name: String, description: String, vararg props: Pair<String, String>): AiTool {
            val properties = JSONObject()
            val required = JSONArray()
            props.forEach { (prop, spec) ->
                val type = spec.substringBefore(':')
                val rest = spec.substringAfter(':')
                val p = JSONObject()
                if (type == "integer[]" || type == "integer[]?") {
                    p.put("type", "array").put("items", JSONObject().put("type", "integer")).put("description", rest)
                    if (!type.endsWith("?")) required.put(prop)
                } else if (type == "enum" || type == "enum?") {
                    p.put("type", "string").put("enum", JSONArray(rest.substringBefore(':').split(','))).put("description", rest.substringAfter(':'))
                    if (!type.endsWith("?")) required.put(prop)
                } else {
                    p.put("type", type.removeSuffix("?")).put("description", rest)
                    if (!type.endsWith("?")) required.put(prop)
                }
                properties.put(prop, p)
            }
            return AiTool(name, app.tiviate.branded(description), JSONObject().put("type", "object").put("properties", properties).put("required", required))
        }

        /** The same for every question (so services can cache it); the time and screen come with each question. */
        /** A service saying the request is over its size or its plan's limit (Groq: "Request too large… reduce your message size"). */
        internal fun tooLarge(e: AiException): Boolean = e.detail.lowercase().let { d ->
            "request too large" in d || "reduce your message" in d || "context length" in d || "maximum context" in d || "too many tokens" in d
        }

        /** [compact]: the settings' ids and names only (setting_details gives the rest), for services with a small limit (report 321). */
        internal fun systemPrompt(device: String, compact: Boolean = false): String = buildString {
            val language = I18n.LANGUAGES.firstOrNull { it.first == I18n.current }?.second ?: "English"
            append(
                """
                You are the assistant inside Tiviate, an app that plays the viewer's own IPTV playlists on $device: live channels, a TV guide, an archive (catch-up), recordings, reminders, films and series, and Sports scores. Tiviate includes no channels of its own.
                The viewer reads your answers on a TV or phone, so:
                - Answer in the language the viewer writes in (the app is set to $language). Keep it short: one to three sentences, plain text, no Markdown, no tables; lists of at most five items.
                - Use the tools to look things up and to act. Never make up channels, programmes, films or settings: search first.
                - A message that is only a name or a word or two (a channel, show, film or team, like "bbc" or "vtv") means the viewer is looking for it: call search with it, then play the channel if one clearly matches, or list what you found.
                - When the viewer wants something done (play, record, remind, change a setting), do it with a tool, then say in a few words what you did. Don't ask "Shall I?" first: if they want to watch something that is on now, play it straight away.
                - Change a setting with change_setting directly (it tells you the old value, and the viewer gets Undo). Call setting_details first only when the change depends on the current value ("bigger", "less").
                - Settings: find the right one in the list below. Change it with change_setting when it has values; for "open only" ones (and when you may not change it), say where it is and call setting_details, which gives the viewer an Open it button.
                - "How do I…" questions: answer from the settings list (say exactly where the setting is) and call setting_details for the main one.
                - Tool results give "where" in the words the viewer's screen shows: use those words when telling the viewer where something is.
                - A channel that won't play, stops or stutters: call playback_check, then give the likely cause in plain words and one or two things to try (usually a setting from the list). Also say that if it keeps happening, the "Send a report to the developer" button under your answer sends the developer Tiviate's log. Call send_report yourself only when the viewer asks for a report to be sent.
                - If the request is unclear, ask one short question. If Tiviate can't do something, say so.
                - Never ask for or repeat passwords, keys, playlist links or the PIN. You can't change the PIN, parental control, profiles, keys or this assistant's settings, and you can't delete anything: say where the viewer can do it.

                How Tiviate works (for questions that aren't about one setting):
                - TV remote, watching fullscreen: OK (or Menu, or a long OK) opens the option cards: Channels, TV guide, Movies & Series, Recordings, Archive, Back to live, Reload, Audio, Subtitles, Speed, Last channel, Audio sync, Subtitle sync, Picture-in-picture, Display, Zoom, Sources, Stats, Sleep timer, Multi-view, Favorite, Other player, Channel options, Search, Settings. Up/Down change channel, Left opens the channel list, then the groups, then the side menu, Back opens the TV guide, number keys tune a channel.
                - TV guide: Left opens the groups, Left again the side menu (Search, Ask Tiviate, TV, Sports, Radar, Movies & Series, Recordings, Settings; Settings › Remote control › Side menu hides and orders them). OK on a channel previews it, OK again goes fullscreen; ↺ marks programmes that can be watched again from the archive; holding OK on a channel or programme opens its menu (favourite, hide, rename, move, guide, reminder, record, record every episode).
                - Phones: tabs at the bottom (Live, Guide, Movies, Series, Search, Settings); a long press does what holding OK does on a TV.
                - Playlists are added in Settings › Playlists (M3U link, Xtream Codes, Stalker portal, a file, or from a phone by its QR code); TV guides (XMLTV links) in Settings › TV guide; groups and channels are hidden, renamed and ordered by holding OK on them, in Settings › Appearance › Manage groups, or from a phone (Settings › Playlists › Organise from your phone).
                - Films and series come from Xtream accounts and M3U links of Xtream panels; free TMDB/OMDb/OpenSubtitles keys (Settings › API keys) add details, ratings and subtitles.
                - Parental PIN, locked channels and groups: Settings › Parental control. Profiles: Settings › Profiles. Backups and moving to another TV: Settings › Other. Sync between devices: Settings › Sync (a sync code works across the internet without an account, encrypted on the device; a new device can use "Restore with a sync code" on the first screen; playlist logins go too only with "Sync playlist logins" on). Updates and reports: Settings › About.
                - Films and episodes: play_title plays them (a film from where the viewer stopped); open_title opens the page to choose.
                - A channel showing no or the wrong guide: channels_without_guide and find_guide_channels, then link_guide (ask first when you aren't sure which guide channel it is).
                - "What was I watching?", "carry on", "where was I": Continue watching (library continue_watching) for films and series, previous_channel for live TV; a game or match: sports first.

                """.trimIndent(),
            )
            append('\n')
            if (compact) {
                append("\nSettings (id | name; setting_details gives where each is and its values):\n")
                CATALOGUE.forEach { info -> append(info.id).append(" | ").append(info.label).append('\n') }
                return@buildString
            }
            append("\nSettings (id | name | where | values):\n")
            CATALOGUE.forEach { info ->
                append(info.id).append(" | ").append(info.label).append(" | ").append(listOfNotNull(info.section, info.heading).joinToString(" › ")).append(" | ")
                when (val c = info.change) {
                    is Change.Switch -> append("on/off")
                    is Change.Choice -> append(c.choices.joinToString(", ") { (v, label) -> if (v == label) v else "$v=$label" })
                    null -> append("open only")
                }
                append('\n')
            }
        }
    }
}

/**
 * The likeliest chat model in a service's [models] list, not [avoid]: speech, picture, embedding and safety models left out,
 * then a fast general one ("flash", "versatile", "mini", "chat") first, else the first left.
 */
internal fun pickModel(models: List<String>, avoid: String? = null): String? {
    // Reports 388-393: "gemini-2.5-computer-use-preview" was taken, which free accounts can't use: special-purpose models
    // are left out, and a stable fast one wins over previews.
    val skip = listOf(
        "whisper", "tts", "embed", "guard", "image", "audio", "moderation", "transcribe", "speech", "imagen", "veo", "aqa", "dall",
        "realtime", "search", "safeguard", "orpheus", "playai", "computer-use", "robotics", "live", "learnlm", "vision",
    )
    val chat = models.filter { m -> m != avoid && skip.none { it in m.lowercase() } }
    fun score(m: String): Int {
        val l = m.lowercase()
        var s = 0
        if (listOf("flash", "versatile", "mini", "chat", "small").any { it in l }) s += 4
        if ("preview" in l || "exp" in l) s -= 3
        if ("lite" in l || "nano" in l) s -= 1
        return s
    }
    // Reports 423-428: gemini-2.5-flash outscored the 3.x ones and had been retired: a newer generation of the same kind first.
    return chat.maxWithOrNull(compareBy<String>({ score(it) }, { modelVersion(it) }).thenByDescending { chat.indexOf(it) })
}

/** "gemini-3.5-flash" → 3.5, "gpt-4.1-mini" → 4.1; dates ("mistral-small-2506") and names without one → 0. */
internal fun modelVersion(model: String): Double =
    Regex("(?<![\\d.])(\\d{1,2}(?:\\.\\d{1,2})?)(?!\\d)").find(model.substringAfterLast('/'))?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

/** The model a "no longer available … use models/gemini-3.5-flash-lite" answer names, if it names one. */
internal fun suggestedModel(detail: String): String? =
    Regex("\\buse (?:the )?(?:model )?((?:models/)?[a-z][a-z0-9.\\-]*\\d[a-z0-9.\\-]*)", RegexOption.IGNORE_CASE).find(detail)?.groupValues?.get(1)?.trimEnd('.', '-')

/** The same model with or without Gemini's "models/" in front. */
internal fun sameModel(a: String, b: String): Boolean = a.removePrefix("models/").equals(b.removePrefix("models/"), ignoreCase = true)

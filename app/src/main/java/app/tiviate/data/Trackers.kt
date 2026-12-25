package app.tiviate.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.tiviate.core.meta.Kind
import app.tiviate.core.meta.TitleCleaner
import app.tiviate.data.db.TiviateDatabase
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Trakt and Simkl settings, this device only: the viewer's own client IDs (null = Tiviate's) and the accounts connected ([TrackerAccount.encode]). */
data class WatchSync(val traktClientId: String? = null, val traktAccount: String? = null, val simklClientId: String? = null, val simklAccount: String? = null) {
    // AppSettings printed in a log or a crash report mustn't carry the tokens.
    override fun toString() = "WatchSync(trakt=${traktAccount != null}, simkl=${simklAccount != null})"
}

/** Trakt and Simkl keep a list of what the viewer watched; Tiviate talks to them only once an account is connected (Settings → API keys). */
enum class Tracker(val label: String, private val builtInId: String) {
    TRAKT("Trakt", "QJuk7zE9-onn0_n8j6eWk3QEQILaJky42pzaD8lm_Lg"),
    SIMKL("Simkl", "04010d58c44415994a01978ccae65e352898571450d1a19382542cc83623cf8c");

    /** The viewer's own client ID (Settings), else Tiviate's. */
    fun clientId(s: AppSettings) = ownClientId(s)?.trim()?.ifEmpty { null } ?: builtInId

    fun ownClientId(s: AppSettings) = if (this == TRAKT) s.watchSync.traktClientId else s.watchSync.simklClientId

    /** The account connected, while it was made with the client ID in use: another ID needs connecting again. */
    fun account(s: AppSettings): TrackerAccount? = stored(s)?.takeIf { it.clientId == clientId(s) }

    internal fun stored(s: AppSettings) = TrackerAccount.decode(if (this == TRAKT) s.watchSync.traktAccount else s.watchSync.simklAccount)

    fun withAccount(s: AppSettings, a: TrackerAccount?) =
        s.copy(watchSync = if (this == TRAKT) s.watchSync.copy(traktAccount = a?.encode()) else s.watchSync.copy(simklAccount = a?.encode()))

    fun withClientId(s: AppSettings, id: String?) =
        s.copy(watchSync = if (this == TRAKT) s.watchSync.copy(traktClientId = id) else s.watchSync.copy(simklClientId = id))
}

/** A connected account: its tokens, when the access token runs out, the account's name and the client ID it was made with. */
data class TrackerAccount(val access: String, val refresh: String?, val expiresAtMs: Long, val user: String?, val clientId: String) {
    fun encode(): String = JSONObject().put("access", access).put("refresh", refresh).put("expires", expiresAtMs).put("user", user).put("client", clientId).toString()

    // An account printed in a log or a crash report mustn't give its tokens away.
    override fun toString() = "TrackerAccount(user=$user)"

    companion object {
        fun decode(json: String?): TrackerAccount? {
            val o = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
            return TrackerAccount(o.str("access") ?: return null, o.str("refresh"), o.optLong("expires"), o.str("user"), o.optString("client"))
        }
    }
}

/** A code the viewer enters at [url] (or scans: [qrUrl], with the code in it where the service allows); asked every [intervalSec] until [expiresAtMs]. */
data class DeviceCode(val deviceCode: String, val userCode: String, val url: String, val qrUrl: String, val intervalSec: Int, val expiresAtMs: Long)

enum class PollResult { WAITING, SLOW_DOWN, CONNECTED, DENIED, EXPIRED, FAILED }

/** A film, a series (on a watchlist) or an episode ([season] and [episode] set) as Trakt and Simkl take it. */
data class Media(
    val title: String, val year: Int?, val tmdb: Long? = null, val imdb: String? = null,
    val show: Boolean = false, val season: Int? = null, val episode: Int? = null,
) {
    /** The library's title [name] ([year], TMDB/IMDb ids when known) is this one: by id, else by name and year (one apart, as Top 10 matches). */
    fun matches(name: String, year: Int?, tmdb: Long?, imdb: String?): Boolean {
        if (tmdb != null && this.tmdb != null) return tmdb == this.tmdb
        if (imdb != null && this.imdb != null) return imdb == this.imdb
        val y = year ?: TitleCleaner.year(name)
        return (y == null || this.year == null || abs(y - this.year) <= 1) && TitleCleaner.same(name, title)
    }

    internal fun json(): JSONObject = JSONObject().put("title", title).apply { year?.let { put("year", it) } }
        .put("ids", JSONObject().apply { tmdb?.let { put("tmdb", it) }; imdb?.let { put("imdb", it) } })

    /** The film, or the series with the episode's season and number, and how far it got (0–100). */
    internal fun scrobbleBody(percent: Float): JSONObject =
        (if (show) JSONObject().put("show", json()).put("episode", JSONObject().put("season", season).put("number", episode)) else JSONObject().put("movie", json()))
            .put("progress", (percent.coerceIn(0f, 100f) * 100).roundToInt() / 100.0)

    internal fun save(): JSONObject = json().put("show", show)

    companion object {
        /** A title from a service's answer (Trakt sends TMDB ids as numbers, Simkl as text). */
        internal fun of(o: JSONObject, show: Boolean): Media? {
            val ids = o.optJSONObject("ids")
            return Media(o.str("title") ?: return null, o.optInt("year").takeIf { it > 0 }, ids?.opt("tmdb")?.toString()?.toLongOrNull(), ids?.str("imdb"), show)
        }
    }
}

/** History entries: films, and each series once with its seasons' episodes (both services take the same shape). */
internal fun historyBody(items: List<Media>): JSONObject {
    val movies = JSONArray()
    val shows = LinkedHashMap<Media, JSONObject>()
    for (m in items) {
        if (!m.show) { movies.put(m.json()); continue }
        val season = m.season ?: continue
        val episode = m.episode ?: continue
        val show = shows.getOrPut(m.copy(season = null, episode = null)) { m.json().put("seasons", JSONArray()) }
        val seasons = show.getJSONArray("seasons")
        val s = seasons.objects().firstOrNull { it.optInt("number") == season } ?: JSONObject().put("number", season).put("episodes", JSONArray()).also { seasons.put(it) }
        s.getJSONArray("episodes").put(JSONObject().put("number", episode))
    }
    return JSONObject().put("movies", movies).put("shows", JSONArray(shows.values))
}

/** What a service has for the viewer: the watchlist, the films watched, each series' watched episodes. [fingerprint]: its last activity, to skip unchanged data. */
data class TrackerState(val fingerprint: String, val watchlist: List<Media>, val watchedMovies: List<Media>, val watchedShows: List<Pair<Media, Set<Int>>>) {
    fun movieWatched(name: String, year: Int?, tmdb: Long?, imdb: String?) = watchedMovies.any { it.matches(name, year, tmdb, imdb) }

    /** The series' episodes watched, as (season, episode). */
    fun episodesWatched(name: String, year: Int?, tmdb: Long?, imdb: String?): Set<Pair<Int, Int>> =
        watchedShows.filter { it.first.matches(name, year, tmdb, imdb) }.flatMapTo(HashSet()) { (_, eps) -> eps.map { it / EPISODES to it % EPISODES } }

    fun encode(): String = JSONObject().put("fp", fingerprint)
        .put("watchlist", JSONArray(watchlist.map { it.save() }))
        .put("movies", JSONArray(watchedMovies.map { it.save() }))
        .put("shows", JSONArray(watchedShows.map { (m, eps) -> m.save().put("e", JSONArray(eps.sorted())) }))
        .toString()

    companion object {
        private const val EPISODES = 100_000
        fun code(season: Int, episode: Int) = season * EPISODES + episode

        fun decode(json: String): TrackerState {
            val o = JSONObject(json)
            fun list(key: String) = o.optJSONArray(key)?.objects().orEmpty()
            fun media(m: JSONObject) = Media.of(m, m.optBoolean("show"))
            return TrackerState(
                o.optString("fp"),
                list("watchlist").mapNotNull(::media),
                list("movies").mapNotNull(::media),
                list("shows").mapNotNull { m -> media(m)?.let { it to (m.optJSONArray("e")?.let { e -> (0 until e.length()).mapTo(HashSet()) { e.getInt(it) } } ?: emptySet()) } },
            )
        }

        /** A series' watched episodes from its "seasons" (both services). */
        internal fun episodes(o: JSONObject): Set<Int> = o.optJSONArray("seasons")?.objects().orEmpty()
            .flatMapTo(HashSet()) { s -> s.optJSONArray("episodes")?.objects().orEmpty().map { code(s.optInt("number"), it.optInt("number")) } }
    }
}

/**
 * Trakt and Simkl with the viewer's own account: connecting with a code on a phone (both services' device sign-in, no
 * secret), scrobbling the film player, "Mark watched", and the watchlist and watched titles for Movies & Series.
 * Tokens stay in this device's settings (never in a backup, a sync or the log).
 */
class Trackers(
    private val http: OkHttpClient,
    private val settings: SettingsStore,
    private val dir: File,
    private val appVersion: String,
    private val traktAuth: String = "https://auth.trakt.tv",
    private val traktApi: String = "https://api.trakt.tv",
    private val simklApi: String = "https://api.simkl.com",
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val userAgent = "Tiviate/$appVersion"

    /** The services with an account connected. */
    val connected: Flow<Set<Tracker>> = settings.settings.map { s -> Tracker.entries.filterTo(HashSet()) { it.account(s) != null } }.distinctUntilChanged()

    private suspend fun connectedNow() = settings.settings.first().let { s -> Tracker.entries.filter { it.account(s) != null } }

    private val loaded = MutableStateFlow<Map<Tracker, TrackerState>?>(null)

    /** What each connected service has, as last fetched (kept on this device; [pull] fetches it again). */
    val states: Flow<Map<Tracker, TrackerState>> = loaded.onStart { if (loaded.value == null) load() }.filterNotNull()

    private suspend fun load() = withContext(Dispatchers.IO) {
        val read = Tracker.entries.mapNotNull { t -> file(t).takeIf { it.exists() }?.let { f -> runCatching { t to TrackerState.decode(f.readText()) }.getOrNull() } }.toMap()
        loaded.compareAndSet(null, read)
    }

    private fun file(t: Tracker) = File(dir, "${t.name.lowercase()}.json")

    // --- Connecting

    /** Asks [t] for a code to connect with; throws an IOException in the service's words when it refuses. */
    suspend fun start(t: Tracker): DeviceCode = withContext(Dispatchers.IO) {
        val id = t.clientId(settings.settings.first())
        val r = if (t == Tracker.TRAKT) send(jsonPost("$traktAuth/oauth/device/code", JSONObject().put("client_id", id)))
            else send(formPost("$simklApi/oauth2/device", "client_id" to id, "scope" to "media:read media:write"))
        if (r.code != 200) throw IOException(r.problem())
        val o = JSONObject(r.body)
        val url = o.str("verification_url") ?: o.getString("verification_uri")
        DeviceCode(o.getString("device_code"), o.getString("user_code"), url, o.str("verification_uri_complete") ?: url, o.optInt("interval", 5).coerceAtLeast(1), now() + o.optLong("expires_in", 600) * 1000)
    }

    /** One look whether the viewer let Tiviate in (at the code's interval); [PollResult.CONNECTED] saved the account. Offline counts as waiting. */
    suspend fun poll(t: Tracker, code: DeviceCode): PollResult = withContext(Dispatchers.IO) {
        val id = t.clientId(settings.settings.first())
        val r = try {
            if (t == Tracker.TRAKT) send(jsonPost("$traktAuth/oauth/device/token", JSONObject().put("code", code.deviceCode).put("client_id", id)))
            else send(formPost("$simklApi/oauth2/token", "grant_type" to DEVICE_GRANT, "client_id" to id, "device_code" to code.deviceCode))
        } catch (e: IOException) {
            return@withContext PollResult.WAITING
        }
        if (r.code == 200) {
            connect(t, id, JSONObject(r.body))
            return@withContext PollResult.CONNECTED
        }
        // Trakt answers with the status alone (docs: 400 pending, 410 expired, 418 denied, 429 slow down); Simkl with an OAuth error.
        val error = runCatching { JSONObject(r.body).optString("error") }.getOrDefault("")
        when {
            r.code == 429 || error == "slow_down" -> PollResult.SLOW_DOWN
            error == "authorization_pending" || (t == Tracker.TRAKT && r.code == 400) -> PollResult.WAITING
            r.code == 418 || error == "access_denied" -> PollResult.DENIED
            r.code == 410 || error == "expired_token" -> PollResult.EXPIRED
            else -> PollResult.FAILED.also { EventLog.note(t.label, "sign-in refused: ${r.problem()}") }
        }
    }

    private suspend fun connect(t: Tracker, clientId: String, tokens: JSONObject) {
        val account = TrackerAccount(tokens.getString("access_token"), tokens.str("refresh_token"), now() + tokens.optLong("expires_in", WEEK_S) * 1000, null, clientId)
        settings.update { t.withAccount(it, account) }
        EventLog.note(t.label, "connected")
        // The account's name for Settings; without it, "Connected" says enough.
        val user = attempt { api(t, "/users/settings")?.takeIf { it.code == 200 }?.let { JSONObject(it.body).optJSONObject("user") } }.getOrNull()
        val name = user?.let { it.str("name") ?: it.str("username") } ?: return
        settings.update { s -> t.account(s)?.let { t.withAccount(s, it.copy(user = name)) } ?: s }
    }

    /** Ends the sign-in at the service where it can (best effort), then forgets it and what was fetched. */
    suspend fun disconnect(t: Tracker) = withContext(Dispatchers.IO) {
        t.stored(settings.settings.first())?.let { a ->
            attempt {
                if (t == Tracker.TRAKT) send(jsonPost("$traktAuth/oauth/revoke", JSONObject().put("token", a.access).put("client_id", a.clientId)))
                // Revoking either Simkl token ends both.
                else send(formPost("$simklApi/oauth2/revoke", "client_id" to a.clientId, "token" to (a.refresh ?: a.access)))
            }.onFailure { EventLog.note(t.label, "couldn't end the sign-in at ${t.label}: ${it.message}") }
        }
        settings.update { t.withAccount(it, null) }
        file(t).delete()
        loaded.update { it?.minus(t) }
        synchronized(pending) { pending.removeAll { it.first == t } }
        EventLog.note(t.label, "disconnected")
    }

    private val locks = Tracker.entries.associateWith { Mutex() }

    /**
     * An access token that works now: refreshed a day before it runs out, or at once after a 401 ([force]). One at a time:
     * Trakt's refresh tokens work once, and two refreshes would end the sign-in. Null when not connected (any more).
     */
    private suspend fun token(t: Tracker, force: Boolean = false): String? = locks.getValue(t).withLock {
        val a = t.account(settings.settings.first()) ?: return null
        if (!force && a.expiresAtMs - now() > DAY_MS) return a.access
        val refresh = a.refresh ?: return a.access
        val r = try {
            if (t == Tracker.TRAKT) send(jsonPost("$traktAuth/oauth/token", JSONObject().put("refresh_token", refresh).put("client_id", a.clientId).put("redirect_uri", OOB).put("grant_type", "refresh_token")))
            else send(formPost("$simklApi/oauth2/token", "grant_type" to "refresh_token", "client_id" to a.clientId, "refresh_token" to refresh))
        } catch (e: IOException) {
            return a.access // offline: the old token may still do
        }
        if (r.code == 200) {
            val o = JSONObject(r.body)
            val next = a.copy(access = o.getString("access_token"), refresh = o.str("refresh_token") ?: refresh, expiresAtMs = now() + o.optLong("expires_in", WEEK_S) * 1000)
            settings.update { t.withAccount(it, next) }
            return next.access
        }
        if (r.code == 401 || (r.code == 400 && "invalid_grant" in r.body)) {
            // Ended on the website, or unused for months: the old token is no good either.
            EventLog.note(t.label, "the sign-in ended (${r.problem()}); connect again in Settings → API keys")
            settings.update { t.withAccount(it, null) }
            return null
        }
        a.access
    }

    /** [path] on [t]'s API as the viewer (GET, or POST with [body]); null when not connected. A 401 refreshes the token once. Throws offline. */
    private suspend fun api(t: Tracker, path: String, body: JSONObject? = null): Answer? = withContext(Dispatchers.IO) {
        var token = token(t) ?: return@withContext null
        val id = t.clientId(settings.settings.first())
        val url = if (t == Tracker.TRAKT) traktApi + path
            else simklApi + path + (if ('?' in path) "&" else "?") + "client_id=" + enc(id) + "&app-name=tiviate&app-version=" + enc(appVersion)
        var answer: Answer? = null
        for (round in 0..1) {
            val b = Request.Builder().url(url).header("Authorization", "Bearer $token").header("User-Agent", userAgent).header("Content-Type", "application/json")
            if (t == Tracker.TRAKT) b.header("trakt-api-version", "2").header("trakt-api-key", id) else b.header("simkl-api-key", id)
            if (body != null) b.post(body.toString().toRequestBody(JSON))
            answer = send(b.build())
            if (answer.code != 401 || round == 1) break
            token = token(t, force = true) ?: return@withContext null
        }
        answer
    }

    // --- Playing and marking

    private val scrobbling = Mutex()

    /**
     * Films and episodes that count as watched but didn't reach a service (offline): sent with the next [pull].
     * shortcut: kept in memory, at most [MAX_PENDING]; a restart before then forgets them. Keep them in a file if that's missed.
     */
    private val pending = ArrayDeque<Pair<Tracker, Media>>()

    /** "start", "pause" or "stop" of [m] at [percent] to each connected service, in order, one at a time. Never throws: playback goes on. */
    suspend fun scrobble(action: String, m: Media, percent: Float) = scrobbling.withLock {
        for (t in connectedNow()) {
            val r = attempt { api(t, "/scrobble/$action", m.scrobbleBody(percent)) }
            val a = r.getOrNull()
            when {
                // Past 80 % a stop marks it watched: offline, that still has to get there.
                r.isFailure && action == "stop" && percent >= WATCHED_PERCENT -> keep(t, m)
                r.isFailure -> EventLog.note(t.label, "$action not sent: ${r.exceptionOrNull()?.message}")
                // 409: the same title was just scrobbled; 422: stopped under 1 % (Trakt ignores it).
                a != null && a.code !in 200..299 && a.code != 409 && a.code != 422 -> EventLog.note(t.label, "$action: ${a.problem()}")
            }
        }
    }

    /** "Mark watched": [items] go to each connected service's history; offline, with the next [pull]. */
    suspend fun markWatched(items: List<Media>) {
        if (items.isEmpty()) return
        for (t in connectedNow()) {
            val r = attempt { api(t, "/sync/history", historyBody(items)) }
            if (r.isFailure) items.forEach { keep(t, it) }
            r.getOrNull()?.takeIf { it.code !in 200..299 }?.let { EventLog.note(t.label, "history: ${it.problem()}") }
        }
    }

    private fun keep(t: Tracker, m: Media) = synchronized(pending) {
        if (pending.size >= MAX_PENDING) pending.removeFirst().let { EventLog.note(it.first.label, "not sent, dropped: ${it.second.title}") }
        pending.addLast(t to m)
    }

    private suspend fun flush(t: Tracker) {
        val items = synchronized(pending) { pending.filter { it.first == t } }
        if (items.isEmpty()) return
        val a = api(t, "/sync/history", historyBody(items.map { it.second })) ?: return
        if (a.code in 200..299) synchronized(pending) { pending.removeAll(items.toSet()) }
    }

    // --- Fetching the lists

    private val pulling = Mutex()
    private var lastPull = 0L

    /**
     * Each connected service's watchlist and watched titles, fetched again only when its last activity moved (one small
     * call otherwise); at most every 15 minutes unless [force].
     * shortcut: a moved activity fetches the lists whole (not Simkl's date_from deltas); fine for a daily look, switch to deltas if big libraries complain.
     */
    suspend fun pull(force: Boolean = false) = pulling.withLock {
        if (!force && now() - lastPull < PULL_GAP_MS) return@withLock
        lastPull = now()
        if (loaded.value == null) load()
        for (t in connectedNow()) {
            attempt {
                flush(t)
                val act = api(t, if (t == Tracker.TRAKT) "/sync/last_activities" else "/sync/activities") ?: return@attempt
                if (act.code != 200) throw IOException(act.problem())
                val fp = fingerprint(t, JSONObject(act.body))
                if (!force && loaded.value?.get(t)?.fingerprint == fp) return@attempt
                val state = if (t == Tracker.TRAKT) fetchTrakt(fp) else fetchSimkl(fp)
                if (t.account(settings.settings.first()) == null) return@attempt // disconnected meanwhile
                withContext(Dispatchers.IO) { file(t).apply { parentFile?.mkdirs() }.writeText(state.encode()) }
                loaded.update { (it ?: emptyMap()) + (t to state) }
            }.onFailure { EventLog.note(t.label, "lists not fetched: ${it.message}") }
        }
    }

    private suspend fun ok(t: Tracker, path: String): Answer {
        val a = api(t, path) ?: throw IOException("not connected")
        if (a.code != 200) throw IOException(a.problem())
        return a
    }

    private suspend fun fetchTrakt(fp: String): TrackerState {
        // Trakt pages watchlists (a small first page without asking); MAX_PAGES of PAGE titles is plenty for a row.
        suspend fun list(path: String): List<JSONObject> {
            val out = ArrayList<JSONObject>()
            var page = 1
            do {
                val a = ok(Tracker.TRAKT, "$path?page=$page&limit=$PAGE")
                out += JSONArray(a.body).objects()
            } while (page++ < minOf(a.pages, MAX_PAGES))
            return out
        }
        fun List<JSONObject>.titles(key: String, show: Boolean) = mapNotNull { it.optJSONObject(key)?.let { m -> Media.of(m, show) } }
        val watchlist = list("/sync/watchlist/movies/added/desc").titles("movie", false) + list("/sync/watchlist/shows/added/desc").titles("show", true)
        val movies = JSONArray(ok(Tracker.TRAKT, "/sync/watched/movies").body).objects().titles("movie", false)
        val shows = JSONArray(ok(Tracker.TRAKT, "/sync/watched/shows").body).objects().mapNotNull { o -> o.optJSONObject("show")?.let { Media.of(it, true) }?.let { it to TrackerState.episodes(o) } }
        return TrackerState(fp, watchlist, movies, shows)
    }

    private suspend fun fetchSimkl(fp: String): TrackerState {
        suspend fun items(path: String, key: String): List<JSONObject> {
            val body = ok(Tracker.SIMKL, path).body
            // A library with nothing in it comes as null.
            return runCatching { JSONObject(body) }.getOrNull()?.optJSONArray(key)?.objects().orEmpty()
        }
        val movies = items("/sync/all-items/movies", "movies")
        // extended=full with include_all_episodes: each series' watched episodes, also of series marked completed at once.
        val shows = items("/sync/all-items/shows?extended=full&include_all_episodes=yes", "shows")
        fun List<JSONObject>.titles(key: String, show: Boolean) = mapNotNull { it.optJSONObject(key)?.let { m -> Media.of(m, show) } }
        fun List<JSONObject>.planned(yes: Boolean) = filter { (it.optString("status") == "plantowatch") == yes }
        return TrackerState(
            fp,
            movies.planned(true).titles("movie", false) + shows.planned(true).titles("show", true),
            movies.filter { it.optString("status") == "completed" }.titles("movie", false),
            shows.planned(false).mapNotNull { o -> o.optJSONObject("show")?.let { Media.of(it, true) }?.let { it to TrackerState.episodes(o) } },
        )
    }

    // --- Requests

    private class Answer(val code: Int, val body: String, val pages: Int) {
        /** What went wrong, in the service's words. */
        fun problem(): String = runCatching { JSONObject(body).let { listOfNotNull(it.str("error"), it.str("error_description") ?: it.str("message")) } }
            .getOrNull()?.joinToString(": ")?.ifEmpty { null } ?: "HTTP $code"
    }

    private fun send(r: Request): Answer = http.newCall(r).execute().use { Answer(it.code, it.body?.string().orEmpty(), it.header("X-Pagination-Page-Count")?.toIntOrNull() ?: 1) }

    private fun jsonPost(url: String, o: JSONObject) = Request.Builder().url(url).header("User-Agent", userAgent).post(o.toString().toRequestBody(JSON)).build()

    private fun formPost(url: String, vararg fields: Pair<String, String>) =
        Request.Builder().url(url).header("User-Agent", userAgent).post(FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()).build()

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"
        private const val OOB = "urn:ietf:wg:oauth:2.0:oob"
        private const val WEEK_S = 7 * 24 * 3600L
        private const val DAY_MS = 24 * 3_600_000L
        private const val PULL_GAP_MS = 15 * 60_000L
        private const val PAGE = 250
        private const val MAX_PAGES = 4
        private const val MAX_PENDING = 20
        const val WATCHED_PERCENT = 80f

        /** The parts of the last activity that change what Tiviate shows: watched titles and the watchlist. */
        internal fun fingerprint(t: Tracker, o: JSONObject): String = when (t) {
            Tracker.TRAKT -> listOf(
                o.optJSONObject("movies")?.str("watched_at"), o.optJSONObject("episodes")?.str("watched_at"),
                o.optJSONObject("movies")?.str("watchlisted_at"), o.optJSONObject("shows")?.str("watchlisted_at"), o.optJSONObject("watchlist")?.str("updated_at"),
            )
            Tracker.SIMKL -> listOf(o.optJSONObject("movies")?.str("all"), o.optJSONObject("tv_shows")?.str("all"))
        }.joinToString("|")

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}

/** [block] as a result, except a cancellation, which goes on (a closed screen stops its work). */
private inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/** A text value; null for a missing, empty or JSON null one (optString gives "null" for that). */
private fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).ifEmpty { null }

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

/**
 * [item] as Trakt and Simkl take it: the plain title and year, with TMDB and IMDb ids when the viewer has a TMDB key;
 * null for anything but a film or an episode of the library (recordings, downloads, live TV).
 */
suspend fun mediaOf(item: VodPlay, db: TiviateDatabase, library: LibraryRepository, meta: MetaRepository): Media? {
    val episode = item.itemKey.startsWith("episode:")
    val name: String
    val year: Int?
    when {
        episode -> {
            if (item.season == null || item.episode == null) return null
            val s = item.seriesId?.let { db.vod().seriesItem(item.playlistId, it) } ?: return null
            name = s.name
            year = s.year?.take(4)?.toIntOrNull() ?: TitleCleaner.year(s.name)
        }
        item.itemKey.startsWith("movie:") -> {
            name = item.title
            year = TitleCleaner.year(name) ?: run {
                // The provider's details, as the film's page kept them (not asked again).
                val id = item.itemKey.removePrefix("movie:").toLongOrNull() ?: return@run null
                db.playlists().get(item.playlistId)?.let { library.movieDetails(it, id, offline = true).year?.take(4)?.toIntOrNull() }
            }
        }
        else -> return null
    }
    val info = meta.titleInfo(if (episode) Kind.TV else Kind.MOVIE, name, year)
    return Media(TitleCleaner.clean(name), year, info?.id, info?.imdbId, show = episode, season = item.season, episode = item.episode)
}

/** Once a day while an account is connected: the services' watchlists and watched titles (Settings → API keys). */
class TrackerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as app.tiviate.TiviateApp).graph.trackers.pull()
        return Result.success()
    }

    companion object {
        private const val NAME = "tiviate-trackers"

        fun schedule(context: Context, on: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!on) { wm.cancelUniqueWork(NAME); return }
            val request = PeriodicWorkRequestBuilder<TrackerWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

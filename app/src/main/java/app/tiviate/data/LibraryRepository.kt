package app.tiviate.data

import androidx.room.withTransaction
import app.tiviate.core.m3u.VodPlayback
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.core.xtream.XtreamDetails
import app.tiviate.core.xtream.XtreamEpisode
import app.tiviate.core.xtream.XtreamSeriesInfo
import app.tiviate.core.xtream.XtreamUrls
import app.tiviate.core.xtream.XtreamVodJson
import app.tiviate.core.xtream.xtreamCredentialsFromM3uUrl
import app.tiviate.data.db.MovieEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.TitlePrefEntity
import app.tiviate.data.db.VodMarkEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import app.tiviate.core.meta.Kind
import app.tiviate.core.meta.TitleCleaner
import app.tiviate.core.meta.TmdbTitle
import kotlin.math.abs
import app.tiviate.data.db.WatchProgressEntity
import app.tiviate.data.sync.getOrThrow
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** A film or an episode to play (Movies & Series). */
data class VodPlay(
    val playlistId: Long,
    /** "movie:<streamId>" or "episode:<episodeId>", the key of its watch progress. */
    val itemKey: String,
    val title: String,
    val poster: String?,
    val url: String,
    val seriesId: Long? = null,
    val startAtMs: Long = 0,
    val userAgent: String? = null,
    val seriesName: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** Episodes in a row that came on by themselves before this one ("Still watching?"). */
    val autoPlays: Int = 0,
    val playback: VodPlayback? = null,
)

/** A Continue watching card: where the viewer stopped, or ([next]) the episode after the one they finished. */
data class Resume(val progress: WatchProgressEntity, val next: VodPlay? = null)

/** Movies & Series of Xtream accounts, portals and M3U lists: details and episodes on demand, and where the viewer stopped. */
class LibraryRepository(
    private val db: TiviateDatabase,
    private val http: OkHttpClient,
    private val stalker: app.tiviate.data.stalker.StalkerPortal = app.tiviate.data.stalker.StalkerPortal(http),
) {

    fun count(playlistId: Long) = db.vod().libraryCount(playlistId)
    fun seriesCount(playlistId: Long) = db.vod().seriesCount(playlistId)

    /**
     * The playlist Movies & Series show: the one in use when it has films or series, otherwise the first enabled one that
     * does (Reddit, n8th8n: live TV from an M3U link, films from an Xtream account beside it). Null: none has any.
     */
    fun libraryPlaylist(activeId: Long?): Flow<Long?> = activeId?.let { db.vod().libraryPlaylist(it).distinctUntilChanged() } ?: flowOf(null)

    /** The enabled playlists that have films or series (GitHub #201). */
    fun libraryPlaylists(): Flow<List<PlaylistEntity>> = db.vod().libraryPlaylists().distinctUntilChanged()

    /** How many films and series Movies & Series show for [activeId] ([libraryPlaylist]'s). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun shownCount(activeId: Long?): Flow<Int> = libraryPlaylist(activeId).flatMapLatest { it?.let(::count) ?: flowOf(0) }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun shownSeriesCount(activeId: Long?): Flow<Int> = libraryPlaylist(activeId).flatMapLatest { it?.let(::seriesCount) ?: flowOf(0) }

    /** With [offline], only what was kept before (nothing: empty details), the provider isn't asked. */
    suspend fun movieDetails(p: PlaylistEntity, streamId: Long, offline: Boolean = false): XtreamDetails = withContext(Dispatchers.IO) {
        // shortcut: a portal's film list has no separate details call here; the page shows what the list gave. An M3U list has none.
        if (libraryCreds(p) == null) return@withContext XtreamDetails()
        // Kept a week (a film on My list: for good): the home's large picture and the film's page show at once.
        val key = "${p.id}|$streamId"
        val now = System.currentTimeMillis()
        val saved = db.vod().isMarked(p.id, movieKey(streamId), MY_LIST).first()
        db.vod().cached(VOD_INFO, key)?.takeIf { saved || offline || now - it.fetchedAt < VOD_INFO_MS }
            ?.let { runCatching { XtreamVodJson.movieDetails(okio.Buffer().writeUtf8(it.json)) }.getOrNull() }
            ?.let { return@withContext it }
        if (offline) return@withContext XtreamDetails()
        runCatching {
            val body = http.getOrThrow(XtreamUrls.api(creds(p), "get_vod_info") + "&vod_id=$streamId", p.userAgent, "Film").use { it.body.string() }
            XtreamVodJson.movieDetails(okio.Buffer().writeUtf8(body)).also {
                db.withTransaction {
                    db.vod().cache(app.tiviate.data.db.MetaCacheEntity(VOD_INFO, key, body, now))
                    db.vod().dropOldFilmDetails(now - VOD_INFO_MS) // every film looked at leaves one: those of a week ago go
                }
            }
        }.getOrDefault(XtreamDetails())
    }

    /**
     * Throws when the provider can't be reached (the page then offers to try again). A series on My list keeps its
     * episodes in the database until the provider adds new ones, so it is asked once per change.
     */
    suspend fun seriesInfo(p: PlaylistEntity, seriesId: Long, client: OkHttpClient = http): XtreamSeriesInfo = withContext(Dispatchers.IO) {
        val listed = db.vod().listEpisodes(p.id, seriesId)
        if (listed.isNotEmpty()) return@withContext XtreamSeriesInfo(XtreamDetails(), listed.map {
            XtreamEpisode(it.episodeId, it.season, it.episode, it.title.ifEmpty { app.tiviate.ui.tf("Episode %d", it.episode) }, it.link, null, null, null, playback = it.playback)
        })
        val saved = p.type != PlaylistType.STALKER && db.vod().isMarked(p.id, seriesKey(seriesId), MY_LIST).first()
        val prefix = "${p.id}|$seriesId|"
        val lastModified = db.vod().seriesItem(p.id, seriesId)?.lastModified
        val key = prefix + lastModified
        val now = System.currentTimeMillis()
        // A provider that doesn't say when it adds episodes: the kept list is asked again after a day.
        val stored = if (!saved) null else runCatching { db.vod().cached(SERIES_INFO, key) }.onFailure { db.vod().uncache(SERIES_INFO, prefix) }.getOrNull()
            ?.takeIf { lastModified != null || now - it.fetchedAt < SERIES_INFO_UNDATED_MS }
            ?.let { runCatching { XtreamVodJson.seriesInfo(okio.Buffer().writeUtf8(it.json)) }.getOrNull() }
        val info = stored ?: if (p.type == PlaylistType.STALKER) portalSeriesInfo(p, seriesId)
        else client.getOrThrow(XtreamUrls.api(creds(p), "get_series_info") + "&series_id=$seriesId", p.userAgent, "Series").use { r ->
            // Too big to keep: read as it comes, as for any series (not held in memory whole, as a kept one is).
            if (!saved || r.body.contentLength() >= SERIES_INFO_MAX) return@use XtreamVodJson.seriesInfo(r.body.source())
            val body = okio.Buffer().also { it.writeAll(r.body.source()) }
            val bytes = body.size
            val json = body.readUtf8()
            XtreamVodJson.seriesInfo(okio.Buffer().writeUtf8(json)).also {
                // shortcut: lists over 1 MB are not kept (a database row is read in one 2 MB window); split them if a series needs it.
                if (it.episodes.isNotEmpty() && bytes < SERIES_INFO_MAX) db.withTransaction {
                    db.vod().uncache(SERIES_INFO, prefix)
                    db.vod().cache(app.tiviate.data.db.MetaCacheEntity(SERIES_INFO, key, json, now))
                }
            }
        }
        // Some providers list an episode twice in a season: the season's list closed Tiviate (report #251) and "next" replayed it.
        info.copy(episodes = info.episodes.distinctBy { it.season to it.id })
    }

    fun moviePlay(p: PlaylistEntity, m: MovieEntity, startAtMs: Long) =
        if (p.type == PlaylistType.STALKER) {
            // A portal film keeps the portal's command where an Xtream film keeps its file type (GitHub #108).
            VodPlay(p.id, movieKey(m.streamId), m.name, m.poster, app.tiviate.data.stalker.StalkerLinks.vod(p.id, m.extension), null, startAtMs, portalAgent(p))
        } else {
            VodPlay(p.id, movieKey(m.streamId), m.name, m.poster, ownLink(m.extension) ?: XtreamUrls.movie(creds(p), m.streamId, m.extension), null, startAtMs, ownAgent(m.extension) ?: p.userAgent, playback = m.playback)
        }

    /** A title of an M3U list keeps its whole link, and its own User-Agent after a "|", where an Xtream one keeps its file type. */
    private fun ownLink(extension: String) = extension.takeIf { "://" in it }?.substringBefore('|')
    private fun ownAgent(extension: String) = extension.takeIf { "://" in it }?.substringAfter('|', "")?.ifEmpty { null }

    fun episodePlay(p: PlaylistEntity, seriesId: Long, seriesName: String, e: XtreamEpisode, poster: String?, startAtMs: Long) = VodPlay(
        p.id, episodeKey(e.id), "$seriesName · S${e.season} E${e.episode} · ${e.title}", e.image ?: poster,
        if (p.type == PlaylistType.STALKER) app.tiviate.data.stalker.StalkerLinks.vod(p.id, e.extension, e.episode) else ownLink(e.extension) ?: XtreamUrls.episode(creds(p), e.id, e.extension),
        seriesId, startAtMs, if (p.type == PlaylistType.STALKER) portalAgent(p) else ownAgent(e.extension) ?: p.userAgent,
        seriesName = seriesName, season = e.season, episode = e.episode, playback = e.playback,
    )

    /** A portal's streams want the MAG box's User-Agent when the playlist sets none (as its channels). */
    private fun portalAgent(p: PlaylistEntity) = p.userAgent ?: app.tiviate.data.stalker.StalkerPortal.MAG_AGENT

    /**
     * A portal series' episodes, from its seasons (GitHub #108): each season's command plays its episodes by number. The
     * episode ids are made from the series, season and number (the portal has none), unique within the playlist.
     */
    private fun portalSeriesInfo(p: PlaylistEntity, seriesId: Long): XtreamSeriesInfo {
        val portal = p.url ?: throw java.io.IOException("No portal address")
        val mac = p.xtreamUser ?: throw java.io.IOException("No MAC address")
        val seasons = stalker.seasons(portal, mac, p.userAgent, p.xtreamPass, seriesId.toString())
        if (seasons.isEmpty()) throw java.io.IOException("The portal sent no seasons for this series")
        val episodes = seasons.flatMap { s ->
            s.episodes.map { n ->
                XtreamEpisode(seriesId * 1_000_000 + s.number * 1_000L + n, s.number, n, app.tiviate.ui.tf("Episode %d", n), s.cmd, null, null, null)
            }
        }
        return XtreamSeriesInfo(XtreamDetails(), episodes)
    }

    suspend fun progress(playlistId: Long, key: String): WatchProgressEntity? = db.vod().progress(playlistId, key)
    /** In parts: Android 9's SQLite takes at most 999 values in one query, and a long series has more episodes. */
    fun progressFor(playlistId: Long, keys: List<String>): kotlinx.coroutines.flow.Flow<List<app.tiviate.data.db.WatchProgressEntity>> =
        if (keys.size <= 900) db.vod().progressFor(playlistId, keys)
        else kotlinx.coroutines.flow.combine(keys.chunked(900).map { db.vod().progressFor(playlistId, it) }) { parts -> parts.flatMap { it } }
    /** The episode after [item] (by season, then number), from where the viewer stopped in it; null after the last. */
    suspend fun nextEpisode(item: VodPlay): VodPlay? {
        val seriesId = item.seriesId ?: return null
        val p = db.playlists().get(item.playlistId) ?: return null
        val series = db.vod().seriesItem(p.id, seriesId) ?: return null
        return episodeAfter(p, seriesId, item.itemKey, http)?.let { playFrom(p, series, it) }
    }

    private suspend fun episodeAfter(p: PlaylistEntity, seriesId: Long, itemKey: String, client: OkHttpClient): XtreamEpisode? {
        val episodes = seriesInfo(p, seriesId, client).episodes.sortedWith(compareBy({ it.season }, { it.episode }))
        val i = episodes.indexOfFirst { episodeKey(it.id) == itemKey }
        return if (i < 0) null else episodes.getOrNull(i + 1)
    }

    /** [e], from where the viewer stopped in it. */
    private suspend fun playFrom(p: PlaylistEntity, series: SeriesEntity, e: XtreamEpisode): VodPlay {
        val at = db.vod().progress(p.id, episodeKey(e.id))?.takeIf { !it.finished }?.positionMs ?: 0
        return episodePlay(p, series.seriesId, series.name, e, series.cover, at)
    }

    /** Every episode of [item]'s series (by season, then number), each from where the viewer stopped: the player's Episodes list. */
    suspend fun episodesOf(item: VodPlay): List<VodPlay> {
        val seriesId = item.seriesId ?: return emptyList()
        val p = db.playlists().get(item.playlistId) ?: return emptyList()
        val series = db.vod().seriesItem(p.id, seriesId) ?: return emptyList()
        val episodes = seriesInfo(p, seriesId).episodes.sortedWith(compareBy({ it.season }, { it.episode }))
        val progress = progressFor(p.id, episodes.map { episodeKey(it.id) }).first().associateBy { it.itemKey }
        return episodes.map { e -> episodePlay(p, seriesId, series.name, e, series.cover, progress[episodeKey(e.id)]?.takeIf { !it.finished }?.positionMs ?: 0) }
    }

    /** "Mark season watched": each of [episodes] counts as watched, in order, so the next one comes after the last. */
    suspend fun markWatched(p: PlaylistEntity, s: SeriesEntity, episodes: List<XtreamEpisode>, now: Long = System.currentTimeMillis()) {
        episodes.sortedWith(compareBy({ it.season }, { it.episode })).forEachIndexed { i, e ->
            val play = episodePlay(p, s.seriesId, s.name, e, s.cover, 0)
            db.vod().saveProgress(WatchProgressEntity(p.id, play.itemKey, play.title, play.poster, 0, (e.durationSec ?: 0) * 1000L, now + i, s.seriesId, true))
        }
    }

    /** What "Watch now" plays for a series: where the viewer stopped, the episode after a finished one, or the first. */
    suspend fun seriesPlay(p: PlaylistEntity, s: app.tiviate.data.db.SeriesEntity): VodPlay? {
        val episodes = seriesInfo(p, s.seriesId).episodes.sortedWith(compareBy({ it.season }, { it.episode }))
        if (episodes.isEmpty()) return null
        val last = db.vod().lastProgressOfSeries(p.id, s.seriesId)
        val i = last?.let { l -> episodes.indexOfFirst { episodeKey(it.id) == l.itemKey } } ?: -1
        val (episode, at) = when {
            last == null || i < 0 -> episodes.first() to 0L
            !last.finished -> episodes[i] to last.positionMs
            else -> (episodes.getOrNull(i + 1) ?: episodes[i]) to 0L
        }
        return episodePlay(p, s.seriesId, s.name, episode, s.cover, at)
    }

    /**
     * Continue watching; a series whose latest episode was finished offers the next one (none: no card; the provider
     * not answering: a card that opens the series). With [early], what is known at once (titles in progress, next
     * episodes found before, also before a restart) shows first, the rest once looked up.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun continueWatching(playlistId: Long, now: Long = System.currentTimeMillis(), early: Boolean = true): Flow<List<Resume>> =
        db.vod().continueWatching(playlistId, now - NEXT_UP_MS).transformLatest { rows ->
            val next = HashMap<String, VodPlay?>() // itemKey → the episode after it, once known
            val unknown = HashSet<String>() // the provider didn't answer: the card opens the series
            fun cards() = rows.mapNotNull { p ->
                when {
                    !p.finished || p.itemKey in unknown -> Resume(p)
                    else -> next[p.itemKey]?.let { Resume(p, it) }
                }
            }.take(RESUME_CARDS)
            val asks = rows.filter { it.finished }.take(NEXT_UP_LOOKUPS).mapNotNull { nextUpAsk(it) }
            for (a in asks) savedNextUp(a)?.let { next[a.itemKey] = it.episode?.let { e -> playFrom(a.playlist, a.series, e) } }
            val left = asks.filter { it.itemKey !in next }
            if (early && left.isNotEmpty()) emit(cards())
            for (a in left) {
                val found = nextUp(a)
                if (found == null) unknown += a.itemKey else next[a.itemKey] = found.episode?.let { playFrom(a.playlist, a.series, it) }
            }
            emit(cards())
        }

    // Xtream panels ban addresses that flood them: one series at a time, cut short, asked again only once the series changes.
    private val nextUpLock = Mutex()
    private val quick = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()

    /** The episode after a finished one; null [episode]: it was the last. */
    private class NextUp(val episode: XtreamEpisode?)

    private class NextUpAsk(val playlist: PlaylistEntity, val series: SeriesEntity, val itemKey: String, val key: String, val watchedAt: Long)

    /** This run's answers; the database keeps those of the [NEXT_UP_KEPT] series watched last. */
    private val nextUpFound = java.util.concurrent.ConcurrentHashMap<String, NextUp>()

    /** What looking up the episode after the finished [p] needs; null when its series is gone. */
    private suspend fun nextUpAsk(p: WatchProgressEntity): NextUpAsk? {
        val playlist = db.playlists().get(p.playlistId) ?: return null
        val series = db.vod().seriesItem(p.playlistId, p.seriesId ?: return null) ?: return null
        // A new login or user agent changes the links: asked again.
        val key = "${p.playlistId}:${series.seriesId}:${p.itemKey}:${series.lastModified}:${libraryCreds(playlist).hashCode()}:${playlist.userAgent}" +
            // An M3U list's own episode: its link may be another one after each update.
            (if (playlist.type != PlaylistType.STALKER && libraryCreds(playlist) == null) ":${series.syncStamp}" else "")
        return NextUpAsk(playlist, series, p.itemKey, key, p.updatedAt)
    }

    /** The episode after [a]'s, remembered; null when the provider can't be reached (asked again later). */
    private suspend fun nextUp(a: NextUpAsk): NextUp? = nextUpLock.withLock {
        savedNextUp(a)?.let { return it }
        // A series on My list answers from its kept episodes, without the provider.
        val e = runCatching { episodeAfter(a.playlist, a.series.seriesId, a.itemKey, quick) }.getOrElse { return null }
        // The episode is already local. Reload its playback data from Room, never the URL-only Next Up cache.
        if (e?.playback != null) return NextUp(e)
        val json = e?.let {
            org.json.JSONObject().put("id", it.id).put("season", it.season).put("episode", it.episode).put("title", it.title)
                .put("ext", it.extension).put("image", it.image).toString()
        }.orEmpty()
        nextUpFound[a.key] = NextUp(e)
        // "The last one" from a provider that doesn't say when it adds episodes: asked again in the next run.
        if (e == null && a.series.lastModified == null) return NextUp(null)
        // fetchedAt holds when the episode was watched: the series watched last stay.
        db.withTransaction {
            db.vod().cache(app.tiviate.data.db.MetaCacheEntity(NEXT_UP, a.key, json, a.watchedAt))
            db.vod().keepNewest(NEXT_UP, NEXT_UP_KEPT)
        }
        NextUp(e)
    }

    /** What [nextUp] found for [a] before; null: not asked yet. */
    private suspend fun savedNextUp(a: NextUpAsk): NextUp? {
        nextUpFound[a.key]?.let { return it }
        val json = db.vod().cached(NEXT_UP, a.key)?.json ?: return null
        if (json.isEmpty()) return NextUp(null)
        return runCatching {
            val o = org.json.JSONObject(json)
            NextUp(XtreamEpisode(o.getLong("id"), o.getInt("season"), o.getInt("episode"), o.getString("title"), o.getString("ext"), null, o.optString("image").ifEmpty { null }, null))
        }.getOrNull()
    }

    /** Takes a card off Continue watching (a series: all its episodes) until the viewer watches it again. */
    suspend fun removeFromContinueWatching(p: WatchProgressEntity, now: Long = System.currentTimeMillis()) =
        db.vod().addMark(VodMarkEntity(p.playlistId, p.seriesId?.let { seriesKey(it) } ?: p.itemKey, REMOVED_FROM_RESUME, now))

    /** The TMDB titles (Top 10, recommendations, a person's films, a Trakt or Simkl watchlist) that this playlist has, in their order; the first [limit] are looked up. */
    suspend fun findInLibrary(playlistId: Long, titles: List<TmdbTitle>, limit: Int = 40): List<Any> {
        fun yearFits(a: Int?, b: Int?) = a == null || b == null || abs(a - b) <= 1
        val found = LinkedHashMap<String, Any>()
        for (t in titles.take(limit)) {
            when (t.kind) {
                Kind.MOVIE -> db.vod().moviesNamedLike(playlistId, t.title)
                    .firstOrNull { TitleCleaner.same(it.name, t.title) && yearFits(TitleCleaner.year(it.name), t.year) }
                    ?.let { found.putIfAbsent("m${it.streamId}", it) }
                Kind.TV -> db.vod().seriesNamedLike(playlistId, t.title)
                    .firstOrNull { TitleCleaner.same(it.name, t.title) && yearFits(it.year?.toIntOrNull() ?: TitleCleaner.year(it.name), t.year) }
                    ?.let { found.putIfAbsent("s${it.seriesId}", it) }
            }
        }
        return found.values.toList()
    }

    // --- My list and favorites ([kind] MY_LIST or FAVORITE)
    fun isMarked(playlistId: Long, itemKey: String, kind: Int) = db.vod().isMarked(playlistId, itemKey, kind)
    fun marks(playlistId: Long, kind: Int) = db.vod().marks(playlistId, kind)
    suspend fun toggleMark(playlistId: Long, itemKey: String, kind: Int) {
        val on = !db.vod().isMarked(playlistId, itemKey, kind).first()
        if (!on) db.vod().removeMark(playlistId, itemKey, kind)
        else db.vod().addMark(VodMarkEntity(playlistId, itemKey, kind, System.currentTimeMillis()))
        if (kind != MY_LIST) return
        // My list keeps a series' episodes and a film's details in the database (the My list tab asks no provider).
        val seriesId = itemKey.removePrefix("series:").takeIf { it != itemKey }?.toLongOrNull()
        val streamId = itemKey.removePrefix("movie:").takeIf { it != itemKey }?.toLongOrNull()
        if (!on) { seriesId?.let { db.vod().uncache(SERIES_INFO, "$playlistId|$it|") }; return }
        val p = db.playlists().get(playlistId) ?: return
        if (seriesId != null) runCatching { seriesInfo(p, seriesId) }
        // Kept for when the provider is away; a provider that doesn't answer now mustn't undo the mark or close Tiviate.
        if (streamId != null) runCatching { movieDetails(p, streamId) }
    }

    // --- Groups the viewer hid: gone from the rows, the grid and search; My list, Favorites and Continue watching keep their titles
    fun groups(playlistId: Long, series: Boolean) = if (series) db.vod().seriesGroups(playlistId) else db.vod().movieGroups(playlistId)
    suspend fun setGroupsHidden(playlistId: Long, series: Boolean, names: List<String?>, hidden: Boolean, now: Long = System.currentTimeMillis()) =
        db.withTransaction {
            for (name in names) {
                val key = groupKey(series, name)
                if (hidden) db.vod().addMark(VodMarkEntity(playlistId, key, HIDDEN_GROUP, now)) else db.vod().removeMark(playlistId, key, HIDDEN_GROUP)
            }
        }

    /** Groups in the viewer's order (Manage groups → Reorder groups); a group the provider adds later goes last. */
    suspend fun reorderGroups(playlistId: Long, series: Boolean, ordered: List<String?>) = db.withTransaction {
        ordered.forEachIndexed { i, name -> db.vod().addMark(VodMarkEntity(playlistId, groupKey(series, name), GROUP_POSITION, i.toLong())) }
    }
    suspend fun resetGroupOrder(playlistId: Long, series: Boolean) = db.vod().removeMarks(playlistId, GROUP_POSITION, groupKey(series, ""))
    private fun groupKey(series: Boolean, name: String?) = (if (series) "scat:" else "mcat:") + name.orEmpty()

    // --- What Tiviate remembers per film or series
    suspend fun pref(playlistId: Long, titleKey: String): TitlePrefEntity? = db.vod().pref(playlistId, titleKey)
    suspend fun updatePref(playlistId: Long, titleKey: String, change: (TitlePrefEntity) -> TitlePrefEntity) =
        db.vod().savePref(change(db.vod().pref(playlistId, titleKey) ?: TitlePrefEntity(playlistId, titleKey)))
    /** The series' page was opened: what was new until now has been seen. */
    suspend fun markSeen(playlistId: Long, seriesId: Long) = updatePref(playlistId, seriesKey(seriesId)) { it.copy(seenAt = System.currentTimeMillis()) }

    /** Saves where playback is; near the end counts as watched (it then starts from the beginning again). */
    suspend fun saveProgress(item: VodPlay, positionMs: Long, durationMs: Long, now: Long = System.currentTimeMillis()) {
        if (durationMs <= 0 || positionMs <= 0) return // left before it started: where it stopped last time stays
        val finished = positionMs >= durationMs * 95 / 100 || (durationMs > 20 * 60_000L && positionMs >= durationMs - FINISHED_MARGIN_MS)
        db.vod().saveProgress(
            WatchProgressEntity(item.playlistId, item.itemKey, item.title, item.poster, if (finished) 0 else positionMs, durationMs, now, item.seriesId, finished),
        )
    }

    /**
     * D#176: [playlistId]'s films and series that [person] played in or directed (TMDB's credits matched by title), as the
     * search lists them (hidden groups and hidden adult titles stay out).
     */
    suspend fun titlesWith(playlistId: Long, person: app.tiviate.core.meta.TmdbPerson): List<Any> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        fun keys(rows: List<app.tiviate.data.db.TitleName>) = rows.groupBy { TitleCleaner.matchKey(it.name) }
        val movies = keys(db.vod().movieNamesBlocking(playlistId))
        val series = keys(db.vod().seriesNamesBlocking(playlistId))
        val found = ArrayList<Any>()
        for (credit in person.credits.take(MAX_CREDITS)) {
            val match = (if (credit.kind == Kind.MOVIE) movies else series)[TitleCleaner.matchKey(credit.title)]?.firstOrNull() ?: continue
            val visible: Any? = if (credit.kind == Kind.MOVIE) db.vod().findMovies(playlistId, match.name, 5).firstOrNull { it.streamId == match.id }
                else db.vod().findSeries(playlistId, match.name, 5).firstOrNull { it.seriesId == match.id }
            visible?.let(found::add)
        }
        found.distinct()
    }

    /**
     * Parental control's "Hide adult films and series" (discussion #177), as the film and series lists read it: a row of
     * its own. Turned on, what the names show is marked at once; the provider's own marks come with each library update.
     */
    suspend fun hideAdult(on: Boolean) {
        if (!on) return db.vod().removeMark(0, ADULT_HIDDEN_KEY, ADULT)
        kotlinx.coroutines.withContext(Dispatchers.IO) { db.playlists().all().forEach { markAdult(db, it.id, null, null, System.currentTimeMillis()) } }
        db.vod().addMark(VodMarkEntity(0, ADULT_HIDDEN_KEY, ADULT, 0))
    }

    companion object {
        /**
         * The films, series and groups for adults of [playlistId]: the ones the provider marks ([flaggedMovies], [flaggedSeries];
         * null keeps the last sync's marks) and the ones whose names say so ([app.tiviate.core.match.Adult]). Written at each
         * library update whatever the setting, so turning it on hides them at once.
         */
        fun markAdult(db: TiviateDatabase, playlistId: Long, flaggedMovies: Set<Long>?, flaggedSeries: Set<Long>?, stamp: Long) {
            val marks = ArrayList<VodMarkEntity>()
            fun scan(rows: List<app.tiviate.data.db.TitleName>, title: String, group: String, flagged: Set<Long>?) {
                rows.mapNotNullTo(HashSet()) { it.category }.filter(app.tiviate.core.match.Adult::group).forEach { marks += VodMarkEntity(playlistId, "$group:$it", ADULT, stamp) }
                rows.filter { (flagged != null && it.id in flagged) || app.tiviate.core.match.Adult.title(it.name) }
                    .forEach { marks += VodMarkEntity(playlistId, "$title:${it.id}", ADULT, stamp) }
            }
            scan(db.vod().movieNamesBlocking(playlistId), "movie", "mcat", flaggedMovies)
            scan(db.vod().seriesNamesBlocking(playlistId), "series", "scat", flaggedSeries)
            db.runInTransaction {
                if (flaggedMovies != null && flaggedSeries != null) db.vod().clearAdultBlocking(playlistId)
                if (marks.isNotEmpty()) db.vod().addMarksBlocking(marks)
            }
        }

        private const val FINISHED_MARGIN_MS = 3 * 60_000L
        /** shortcut: a finished series offers its next episode for 60 days, however often the viewer watches; make it a setting if asked. */
        private const val NEXT_UP_MS = 60 * 24 * 3_600_000L
        private const val NEXT_UP_LOOKUPS = 10
        private const val RESUME_CARDS = 30 // the query reads 40: finished series without a next episode leave room
        const val NEXT_UP = "next_up"
        private const val NEXT_UP_KEPT = 5
        const val SERIES_INFO = "xtream_series_info"
        private const val SERIES_INFO_UNDATED_MS = 24 * 3_600_000L
        private const val SERIES_INFO_MAX = 1_000_000
        const val VOD_INFO = "xtream_vod_info"
        private const val VOD_INFO_MS = 7 * 24 * 3_600_000L
        fun movieKey(streamId: Long) = "movie:$streamId"
        fun episodeKey(episodeId: Long) = "episode:$episodeId"
        fun seriesKey(seriesId: Long) = "series:$seriesId"
        /** Episodes share their series' memory (sound, subtitles, intro). */
        fun titleKey(item: VodPlay) = item.seriesId?.let { seriesKey(it) } ?: item.itemKey
        const val MY_LIST = 0
        const val FAVORITE = 1
        const val HIDDEN_GROUP = 2
        const val REMOVED_FROM_RESUME = 3
        const val GROUP_POSITION = 4
        /** Discussion #177: a title or group for adults (written at each library sync); also the "hide them" switch, on playlist 0. */
        const val ADULT = 5
        /** A person's credits looked at in their library (D#176): enough for the busiest actors. */
        private const val MAX_CREDITS = 150
        const val ADULT_HIDDEN_KEY = "adult:hidden"

        fun creds(p: PlaylistEntity) = requireNotNull(libraryCreds(p))

        /**
         * The Xtream login behind Movies & Series: the account's, or the one in an Xtream panel's M3U link
         * (…/get.php?username=…&password=…; that playlist stays M3U). Null when the playlist has none.
         */
        fun libraryCreds(p: PlaylistEntity): XtreamCredentials? = when (p.type) {
            PlaylistType.XTREAM -> XtreamCredentials(
                XtreamUrls.normalizeServer(requireNotNull(p.xtreamServer)), requireNotNull(p.xtreamUser), requireNotNull(p.xtreamPass),
            )
            PlaylistType.M3U_URL -> p.url?.let(::xtreamCredentialsFromM3uUrl)
            PlaylistType.M3U_FILE, PlaylistType.STALKER -> null
        }
    }
}

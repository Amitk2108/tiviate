package app.tiviate.data

import androidx.room.withTransaction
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
)

/** A Continue watching card: where the viewer stopped, or ([next]) the episode after the one they finished. */
data class Resume(val progress: WatchProgressEntity, val next: VodPlay? = null)

/** Movies & Series of Xtream accounts: details and episodes on demand, and where the viewer stopped. */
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

    /** How many films and series Movies & Series show for [activeId] ([libraryPlaylist]'s). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun shownCount(activeId: Long?): Flow<Int> = libraryPlaylist(activeId).flatMapLatest { it?.let(::count) ?: flowOf(0) }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun shownSeriesCount(activeId: Long?): Flow<Int> = libraryPlaylist(activeId).flatMapLatest { it?.let(::seriesCount) ?: flowOf(0) }

    suspend fun movieDetails(p: PlaylistEntity, streamId: Long): XtreamDetails = withContext(Dispatchers.IO) {
        // shortcut: a portal's film list has no separate details call here; the page shows what the list gave.
        if (p.type == PlaylistType.STALKER) return@withContext XtreamDetails()
        runCatching {
            http.getOrThrow(XtreamUrls.api(creds(p), "get_vod_info") + "&vod_id=$streamId", p.userAgent, "Film").use { XtreamVodJson.movieDetails(it.body.source()) }
        }.getOrDefault(XtreamDetails())
    }

    /** Throws when the provider can't be reached (the page then offers to try again). */
    suspend fun seriesInfo(p: PlaylistEntity, seriesId: Long, client: OkHttpClient = http): XtreamSeriesInfo = withContext(Dispatchers.IO) {
        val info = if (p.type == PlaylistType.STALKER) portalSeriesInfo(p, seriesId)
        else client.getOrThrow(XtreamUrls.api(creds(p), "get_series_info") + "&series_id=$seriesId", p.userAgent, "Series").use { XtreamVodJson.seriesInfo(it.body.source()) }
        // Some providers list an episode twice in a season: the season's list closed Tiviate (report #251) and "next" replayed it.
        info.copy(episodes = info.episodes.distinctBy { it.season to it.id })
    }

    fun moviePlay(p: PlaylistEntity, m: MovieEntity, startAtMs: Long) =
        if (p.type == PlaylistType.STALKER) {
            // A portal film keeps the portal's command where an Xtream film keeps its file type (GitHub #108).
            VodPlay(p.id, movieKey(m.streamId), m.name, m.poster, app.tiviate.data.stalker.StalkerLinks.vod(p.id, m.extension), null, startAtMs, portalAgent(p))
        } else {
            VodPlay(p.id, movieKey(m.streamId), m.name, m.poster, XtreamUrls.movie(creds(p), m.streamId, m.extension), null, startAtMs, p.userAgent)
        }

    fun episodePlay(p: PlaylistEntity, seriesId: Long, seriesName: String, e: XtreamEpisode, poster: String?, startAtMs: Long) = VodPlay(
        p.id, episodeKey(e.id), "$seriesName · S${e.season} E${e.episode} · ${e.title}", e.image ?: poster,
        if (p.type == PlaylistType.STALKER) app.tiviate.data.stalker.StalkerLinks.vod(p.id, e.extension, e.episode) else XtreamUrls.episode(creds(p), e.id, e.extension),
        seriesId, startAtMs, if (p.type == PlaylistType.STALKER) portalAgent(p) else p.userAgent,
        seriesName = seriesName, season = e.season, episode = e.episode,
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
        return nextEpisode(p, series, item.itemKey, http)
    }

    private suspend fun nextEpisode(p: PlaylistEntity, series: SeriesEntity, itemKey: String, client: OkHttpClient): VodPlay? {
        val episodes = seriesInfo(p, series.seriesId, client).episodes.sortedWith(compareBy({ it.season }, { it.episode }))
        val i = episodes.indexOfFirst { episodeKey(it.id) == itemKey }
        if (i < 0) return null
        val next = episodes.getOrNull(i + 1) ?: return null
        val at = db.vod().progress(p.id, episodeKey(next.id))?.takeIf { !it.finished }?.positionMs ?: 0
        return episodePlay(p, series.seriesId, series.name, next, series.cover, at)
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
     * Continue watching; a series whose latest episode was finished offers the next one (none: no card). With [early],
     * what is known at once (titles in progress, next episodes found before) shows first, the rest once looked up.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun continueWatching(playlistId: Long, now: Long = System.currentTimeMillis(), early: Boolean = true): Flow<List<Resume>> =
        db.vod().continueWatching(playlistId, now - NEXT_UP_MS).transformLatest { rows ->
            val next = HashMap<String, VodPlay?>() // itemKey → the episode after it, once known
            fun cards() = rows.mapNotNull { p -> if (!p.finished) Resume(p) else next[p.itemKey]?.let { Resume(p, it) } }.take(RESUME_CARDS)
            val asks = rows.filter { it.finished }.take(NEXT_UP_LOOKUPS).mapNotNull { nextUpAsk(it) }
            nextUpLock.withLock { for (a in asks) if (a.key in nextUpFound) next[a.itemKey] = nextUpFound[a.key] }
            val left = asks.filter { it.itemKey !in next }
            if (early && left.isNotEmpty()) emit(cards())
            for (a in left) next[a.itemKey] = nextUp(a)
            emit(cards())
        }

    // Xtream panels ban addresses that flood them: one series at a time, cut short, asked again only once the series changes.
    private val nextUpLock = Mutex()
    private val nextUpFound = HashMap<String, VodPlay?>() // used under nextUpLock only
    private val quick = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()

    private class NextUpAsk(val playlist: PlaylistEntity, val series: SeriesEntity, val itemKey: String, val key: String)

    /** What looking up the episode after the finished [p] needs; null when its series is gone. */
    private suspend fun nextUpAsk(p: WatchProgressEntity): NextUpAsk? {
        val playlist = db.playlists().get(p.playlistId) ?: return null
        val series = db.vod().seriesItem(p.playlistId, p.seriesId ?: return null) ?: return null
        // A new login or user agent changes the links: asked again.
        val key = "${p.playlistId}:${series.seriesId}:${p.itemKey}:${series.lastModified}:${libraryCreds(playlist).hashCode()}:${playlist.userAgent}"
        return NextUpAsk(playlist, series, p.itemKey, key)
    }

    /** The episode after [a]'s; null after the last one, or when the provider can't be reached (asked again later). */
    private suspend fun nextUp(a: NextUpAsk): VodPlay? = nextUpLock.withLock {
        if (a.key in nextUpFound) return nextUpFound[a.key]
        runCatching { nextEpisode(a.playlist, a.series, a.itemKey, quick) }.onSuccess { nextUpFound[a.key] = it }.getOrNull()
    }

    /** Takes a card off Continue watching (a series: all its episodes) until the viewer watches it again. */
    suspend fun removeFromContinueWatching(p: WatchProgressEntity, now: Long = System.currentTimeMillis()) =
        db.vod().addMark(VodMarkEntity(p.playlistId, p.seriesId?.let { seriesKey(it) } ?: p.itemKey, REMOVED_FROM_RESUME, now))

    /** The TMDB titles (Top 10, recommendations, a person's films) that this playlist has, in their order. */
    suspend fun findInLibrary(playlistId: Long, titles: List<TmdbTitle>): List<Any> {
        fun yearFits(a: Int?, b: Int?) = a == null || b == null || abs(a - b) <= 1
        val found = LinkedHashMap<String, Any>()
        for (t in titles.take(40)) {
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
        if (db.vod().isMarked(playlistId, itemKey, kind).first()) db.vod().removeMark(playlistId, itemKey, kind)
        else db.vod().addMark(VodMarkEntity(playlistId, itemKey, kind, System.currentTimeMillis()))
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

    companion object {
        private const val FINISHED_MARGIN_MS = 3 * 60_000L
        /** shortcut: a finished series offers its next episode for 60 days, however often the viewer watches; make it a setting if asked. */
        private const val NEXT_UP_MS = 60 * 24 * 3_600_000L
        private const val NEXT_UP_LOOKUPS = 10
        private const val RESUME_CARDS = 30 // the query reads 40: finished series without a next episode leave room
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

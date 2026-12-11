package app.tiviate.data.sync

import app.tiviate.core.xtream.XtreamCategory
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.core.xtream.XtreamJson
import app.tiviate.core.xtream.XtreamUrls
import app.tiviate.core.xtream.XtreamVodJson
import app.tiviate.data.LibraryRepository
import app.tiviate.data.db.MovieEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.TiviateDatabase
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Movies & Series of an Xtream account. Loaded after the live channels (which never wait for it);
 * a failure leaves the previous lists in place.
 */
class LibrarySyncer(
    private val db: TiviateDatabase,
    private val http: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _problems = MutableStateFlow<Map<Long, String>>(emptyMap())
    /** Why the last load of a playlist's films or series failed (shown on an empty Movies & Series tab). */
    val problems: StateFlow<Map<Long, String>> = _problems

    /** Big panels take a while to start sending these lists: more patience than for the live channels. */
    private val slow = http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()

    /**
     * Returns how many films and series were loaded (0 for playlists without an Xtream login). Films and series load on their own:
     * one failing keeps that list as it was and still loads the other; it then throws the first failure.
     */
    suspend fun sync(playlistId: Long): Int = withContext(Dispatchers.IO) {
        val p = db.playlists().get(playlistId) ?: return@withContext 0
        val creds = LibraryRepository.libraryCreds(p) ?: run {
            // An M3U link edited away from a panel's: what the old one loaded can't be played any more.
            db.vod().deleteMovies(p.id)
            db.vod().deleteSeries(p.id)
            return@withContext 0
        }
        val stamp = clock()
        // What to load (Settings → Playlists): a list turned off is emptied, not asked for.
        val movies = if (p.loadMovies) runCatching { syncMovies(p, creds, stamp) } else runCatching { db.vod().deleteMovies(p.id); 0 }
        val series = if (p.loadSeries) runCatching { syncSeries(p, creds, stamp) } else runCatching { db.vod().deleteSeries(p.id); 0 }
        // Deleted while its films loaded (GitHub #90): nothing of it stays.
        if (db.playlists().get(p.id) == null) {
            db.vod().deleteMovies(p.id)
            db.vod().deleteSeries(p.id)
            return@withContext 0
        }
        val failure = movies.exceptionOrNull() ?: series.exceptionOrNull()
        _problems.update { if (failure == null) it - p.id else it + (p.id to (failure.message ?: failure.javaClass.simpleName)) }
        if (failure is CancellationException) throw failure
        failure?.let { throw it }
        movies.getOrThrow() + series.getOrThrow()
    }

    private fun syncMovies(p: PlaylistEntity, creds: XtreamCredentials, stamp: Long): Int {
        val http = slow
        val movieCats = rank(http.getOrThrow(XtreamUrls.api(creds, "get_vod_categories"), p.userAgent, "Movie groups").use { XtreamJson.categories(it.body.source()) })
        val movies = ArrayList<MovieEntity>(BATCH)
        var position = 0
        val movieCount = http.getOrThrow(XtreamUrls.api(creds, "get_vod_streams"), p.userAgent, "Movies").use { response ->
            XtreamVodJson.movies(response.body.source()) { m ->
                val (category, rank) = movieCats[m.categoryId] ?: (null to movieCats.size)
                movies += MovieEntity(p.id, m.streamId, m.name, category, m.poster, m.rating, m.extension, m.addedAt, sortIndex(rank, ++position), stamp)
                if (movies.size >= BATCH) { db.vod().upsertMoviesBlocking(ArrayList(movies)); movies.clear() }
            }
        }
        if (movies.isNotEmpty()) db.vod().upsertMoviesBlocking(movies)
        // Only after the list arrived in full: what the provider dropped goes.
        db.vod().deleteStaleMoviesBlocking(p.id, stamp)
        return movieCount
    }

    private fun syncSeries(p: PlaylistEntity, creds: XtreamCredentials, stamp: Long): Int {
        val http = slow
        val seriesCats = rank(http.getOrThrow(XtreamUrls.api(creds, "get_series_categories"), p.userAgent, "Series groups").use { XtreamJson.categories(it.body.source()) })
        val series = ArrayList<SeriesEntity>(BATCH)
        var position = 0
        val seriesCount = http.getOrThrow(XtreamUrls.api(creds, "get_series"), p.userAgent, "Series").use { response ->
            XtreamVodJson.series(response.body.source()) { s ->
                val (category, rank) = seriesCats[s.categoryId] ?: (null to seriesCats.size)
                series += SeriesEntity(
                    p.id, s.seriesId, s.name, category, s.cover, s.plot, s.rating, s.genre, s.year, sortIndex(rank, ++position), stamp,
                    backdrop = s.backdrop, trailer = s.trailer, lastModified = s.lastModified, castNames = s.cast, director = s.director,
                )
                if (series.size >= BATCH) { db.vod().upsertSeriesBlocking(ArrayList(series)); series.clear() }
            }
        }
        if (series.isNotEmpty()) db.vod().upsertSeriesBlocking(series)
        db.vod().deleteStaleSeriesBlocking(p.id, stamp)
        return seriesCount
    }

    /** Category id → (name, position in the provider's order). */
    private fun rank(list: List<XtreamCategory>): Map<String, Pair<String, Int>> =
        list.withIndex().associate { (i, c) -> c.id to (c.name to i) }

    private companion object {
        const val BATCH = 500
        /** Items keep the provider's order inside their category; categories keep theirs. */
        const val BAND = 1_000_000

        fun sortIndex(rank: Int, position: Int): Int =
            (rank.toLong() * BAND + position % BAND).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}

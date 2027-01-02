package app.tiviate.data.db

import androidx.paging.PagingSource
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import app.tiviate.core.m3u.VodPlayback
import kotlinx.coroutines.flow.Flow

/**
 * A film from an Xtream account's "Movies" (VOD), or from an M3U playlist, whose whole link is then in [extension] (with
 * the link's own User-Agent after a "|").
 */
@Entity(tableName = "movie", primaryKeys = ["playlistId", "streamId"], indices = [Index(value = ["playlistId", "category"])])
data class MovieEntity(
    val playlistId: Long,
    val streamId: Long,
    val name: String,
    val category: String?,
    val poster: String?,
    val rating: String?,
    val extension: String,
    val addedAt: Long?,
    val sortIndex: Int,
    val syncStamp: Long,
    @Embedded val playback: VodPlayback? = null,
)

/** A series from an Xtream account; its episodes are fetched when it is opened. */
@Entity(tableName = "series", primaryKeys = ["playlistId", "seriesId"], indices = [Index(value = ["playlistId", "category"])])
data class SeriesEntity(
    val playlistId: Long,
    val seriesId: Long,
    val name: String,
    val category: String?,
    val cover: String?,
    val plot: String?,
    val rating: String?,
    val genre: String?,
    val year: String?,
    val sortIndex: Int,
    val syncStamp: Long,
    val backdrop: String? = null,
    /** A YouTube video ID or link. */
    val trailer: String? = null,
    /** When the provider last added episodes, in ms. */
    val lastModified: Long? = null,
    val castNames: String? = null,
    val director: String? = null,
)

/**
 * An episode an M3U playlist lists itself (its series is a [SeriesEntity]; a panel's episodes are asked for when a series is
 * opened). [link]: as [MovieEntity.extension] of a film in such a list.
 */
@Entity(tableName = "list_episode", primaryKeys = ["playlistId", "episodeId"], indices = [Index(value = ["playlistId", "seriesId"])])
data class ListEpisodeEntity(
    val playlistId: Long,
    val episodeId: Long,
    val seriesId: Long,
    val season: Int,
    val episode: Int,
    val title: String,
    val link: String,
    val syncStamp: Long,
    @Embedded val playback: VodPlayback? = null,
)

/**
 * Where the viewer stopped in a film or an episode ("Continue watching"). [itemKey] is "movie:<streamId>"
 * or "episode:<episodeId>"; [seriesId] is set for episodes.
 */
@Entity(tableName = "watch_progress", primaryKeys = ["playlistId", "itemKey"])
data class WatchProgressEntity(
    val playlistId: Long,
    val itemKey: String,
    val title: String,
    val poster: String?,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val seriesId: Long? = null,
    @ColumnInfo(defaultValue = "0") val finished: Boolean = false,
)

/**
 * A film or series on the viewer's "My list" ([kind] 0) or among their favorites ([kind] 1). [itemKey]: "movie:<id>" or "series:<id>".
 * Also a hidden group ([kind] 2, "mcat:<group>" / "scat:<group>"), a card taken off Continue watching at [addedAt] ([kind] 3)
 * and a group's place in the viewer's order ([kind] 4, the position in [addedAt]).
 */
@Entity(tableName = "vod_mark", primaryKeys = ["playlistId", "itemKey", "kind"])
data class VodMarkEntity(val playlistId: Long, val itemKey: String, val kind: Int, val addedAt: Long)

/**
 * What Tiviate remembers per film or series ([titleKey] "movie:<id>" / "series:<id>"; episodes share their series'):
 * sound and subtitle language ("off" = subtitles off), where the intro ends, when its page was last opened (new
 * episodes) and an online subtitle file.
 */
@Entity(tableName = "title_pref", primaryKeys = ["playlistId", "titleKey"])
data class TitlePrefEntity(
    val playlistId: Long,
    val titleKey: String,
    val audioLang: String? = null,
    val textLang: String? = null,
    val introEndMs: Long? = null,
    val seenAt: Long? = null,
    val subtitlePath: String? = null,
    val subtitleOffsetMs: Int? = null,
)

/** Answers of online services (TMDB, OMDb), kept for a while: [kind] says which question, [query] its key. */
@Entity(tableName = "meta_cache", primaryKeys = ["kind", "query"])
data class MetaCacheEntity(val kind: String, val query: String, val json: String, val fetchedAt: Long)

data class LibraryCategory(val name: String?, val count: Int)

/** A film's or a series' id, name and group, for the adult marks (discussion #177). */
data class TitleName(val id: Long, val name: String, val category: String?)

/** A group for "Manage groups": also the hidden ones. */
data class LibraryGroup(val name: String?, val count: Int, val hidden: Boolean)

/** In a group the viewer hid (vod_mark kind 2), looked up by vod_mark's primary key. */
private const val MOVIE_GROUP_HIDDEN = "EXISTS (SELECT 1 FROM vod_mark k WHERE k.playlistId = movie.playlistId AND k.itemKey = 'mcat:' || IFNULL(movie.category, '') AND k.kind = 2)"
/** Discussion #177: Parental control's "Hide adult films and series" is on (its row: [app.tiviate.data.LibraryRepository.ADULT_HIDDEN_KEY]). */
private const val ADULT_HIDDEN_ON = "EXISTS (SELECT 1 FROM vod_mark h WHERE h.playlistId = 0 AND h.itemKey = 'adult:hidden' AND h.kind = 5)"
/** A film for adults, by its own mark or its group's, while they are hidden. */
private const val MOVIE_ADULT = "($ADULT_HIDDEN_ON AND EXISTS (SELECT 1 FROM vod_mark a WHERE a.playlistId = movie.playlistId AND a.kind = 5 AND a.itemKey IN ('movie:' || movie.streamId, 'mcat:' || IFNULL(movie.category, ''))))"
private const val SERIES_ADULT = "($ADULT_HIDDEN_ON AND EXISTS (SELECT 1 FROM vod_mark a WHERE a.playlistId = series.playlistId AND a.kind = 5 AND a.itemKey IN ('series:' || series.seriesId, 'scat:' || IFNULL(series.category, ''))))"
/** A group of films (or series) for adults while they are hidden: for lists of groups, by the group alone. */
private const val MOVIE_GROUP_ADULT = "($ADULT_HIDDEN_ON AND EXISTS (SELECT 1 FROM vod_mark a WHERE a.playlistId = movie.playlistId AND a.kind = 5 AND a.itemKey = 'mcat:' || IFNULL(movie.category, '')))"
private const val SERIES_GROUP_ADULT = "($ADULT_HIDDEN_ON AND EXISTS (SELECT 1 FROM vod_mark a WHERE a.playlistId = series.playlistId AND a.kind = 5 AND a.itemKey = 'scat:' || IFNULL(series.category, '')))"
private const val SERIES_GROUP_HIDDEN = "EXISTS (SELECT 1 FROM vod_mark k WHERE k.playlistId = series.playlistId AND k.itemKey = 'scat:' || IFNULL(series.category, '') AND k.kind = 2)"

/** The viewer's place for a group (vod_mark kind 4, the position in addedAt); the others follow in the provider's order. */
private const val MOVIE_GROUP_ORDER = "COALESCE((SELECT k.addedAt FROM vod_mark k WHERE k.playlistId = :playlistId AND k.itemKey = 'mcat:' || IFNULL(category, '') AND k.kind = 4), 1000000000 + MIN(sortIndex))"
private const val SERIES_GROUP_ORDER = "COALESCE((SELECT k.addedAt FROM vod_mark k WHERE k.playlistId = :playlistId AND k.itemKey = 'scat:' || IFNULL(category, '') AND k.kind = 4), 1000000000 + MIN(sortIndex))"

/** How a Movies & Series grid is ordered. */
object VodSort {
    const val PROVIDER = 0
    const val NEWEST = 1
    const val NAME = 2
    const val RATING = 3
}

@Dao
interface VodDao {
    @Upsert fun upsertMoviesBlocking(rows: List<MovieEntity>)
    @Upsert fun upsertSeriesBlocking(rows: List<SeriesEntity>)
    @Upsert fun upsertListEpisodesBlocking(rows: List<ListEpisodeEntity>)
    @Query("SELECT * FROM list_episode WHERE playlistId = :playlistId AND seriesId = :seriesId") suspend fun listEpisodes(playlistId: Long, seriesId: Long): List<ListEpisodeEntity>
    @Query("DELETE FROM list_episode WHERE playlistId = :playlistId AND syncStamp != :keep") fun deleteStaleListEpisodesBlocking(playlistId: Long, keep: Long): Int
    @Query("DELETE FROM list_episode WHERE playlistId = :playlistId") fun deleteListEpisodesBlocking(playlistId: Long)

    /** Films and series a panel's (or portal's) own lists gave, not the M3U playlist: they have no link of their own. */
    @Query("SELECT EXISTS (SELECT 1 FROM movie WHERE playlistId = :playlistId AND extension NOT LIKE '%://%')") fun hasPanelMoviesBlocking(playlistId: Long): Boolean
    @Query("SELECT EXISTS (SELECT 1 FROM series WHERE playlistId = :playlistId AND seriesId NOT IN (SELECT seriesId FROM list_episode WHERE playlistId = :playlistId))")
    fun hasPanelSeriesBlocking(playlistId: Long): Boolean
    @Query("DELETE FROM movie WHERE playlistId = :playlistId AND extension NOT LIKE '%://%'") fun deletePanelMoviesBlocking(playlistId: Long)
    @Query("DELETE FROM series WHERE playlistId = :playlistId AND seriesId NOT IN (SELECT seriesId FROM list_episode WHERE playlistId = :playlistId)")
    fun deletePanelSeriesBlocking(playlistId: Long)

    @Query("DELETE FROM movie WHERE playlistId = :playlistId AND syncStamp != :keep") fun deleteStaleMoviesBlocking(playlistId: Long, keep: Long): Int
    @Query("DELETE FROM series WHERE playlistId = :playlistId AND syncStamp != :keep") fun deleteStaleSeriesBlocking(playlistId: Long, keep: Long): Int
    @Query("DELETE FROM movie WHERE playlistId = :playlistId") suspend fun deleteMovies(playlistId: Long)
    @Query("DELETE FROM series WHERE playlistId = :playlistId") suspend fun deleteSeries(playlistId: Long)

    @Query("SELECT (SELECT COUNT(*) FROM movie WHERE playlistId = :playlistId) + (SELECT COUNT(*) FROM series WHERE playlistId = :playlistId)")
    fun libraryCount(playlistId: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM series WHERE playlistId = :playlistId")
    fun seriesCount(playlistId: Long): Flow<Int>

    /** Whose films and series Movies & Series show: [activeId]'s when it has some, otherwise the first enabled playlist's that does. */
    @Query(
        """SELECT p.id FROM playlist p WHERE p.enabled = 1 AND (EXISTS (SELECT 1 FROM movie m WHERE m.playlistId = p.id) OR EXISTS (SELECT 1 FROM series s WHERE s.playlistId = p.id))
           ORDER BY p.id = :activeId DESC, p.sortIndex, p.id LIMIT 1""",
    )
    fun libraryPlaylist(activeId: Long): Flow<Long?>

    /** GitHub #201: the enabled playlists with films or series, in the viewer's order (the playlist chip on Movies & Series). */
    @Query(
        """SELECT p.* FROM playlist p WHERE p.enabled = 1 AND (EXISTS (SELECT 1 FROM movie m WHERE m.playlistId = p.id) OR EXISTS (SELECT 1 FROM series s WHERE s.playlistId = p.id))
           ORDER BY p.sortIndex, p.id""",
    )
    fun libraryPlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT category AS name, COUNT(*) AS count FROM movie WHERE playlistId = :playlistId GROUP BY category HAVING NOT $MOVIE_GROUP_HIDDEN AND NOT $MOVIE_GROUP_ADULT ORDER BY $MOVIE_GROUP_ORDER")
    fun movieCategories(playlistId: Long): Flow<List<LibraryCategory>>

    @Query("SELECT category AS name, COUNT(*) AS count FROM series WHERE playlistId = :playlistId GROUP BY category HAVING NOT $SERIES_GROUP_HIDDEN AND NOT $SERIES_GROUP_ADULT ORDER BY $SERIES_GROUP_ORDER")
    fun seriesCategories(playlistId: Long): Flow<List<LibraryCategory>>

    @Query("SELECT category AS name, COUNT(*) AS count, $MOVIE_GROUP_HIDDEN AS hidden FROM movie WHERE playlistId = :playlistId GROUP BY category ORDER BY $MOVIE_GROUP_ORDER")
    fun movieGroups(playlistId: Long): Flow<List<LibraryGroup>>

    @Query("SELECT category AS name, COUNT(*) AS count, $SERIES_GROUP_HIDDEN AS hidden FROM series WHERE playlistId = :playlistId GROUP BY category ORDER BY $SERIES_GROUP_ORDER")
    fun seriesGroups(playlistId: Long): Flow<List<LibraryGroup>>

    /** Search (the main one): films outside hidden groups whose name has [query]. */
    @Query("SELECT * FROM movie WHERE playlistId = :playlistId AND NOT $MOVIE_GROUP_HIDDEN AND NOT $MOVIE_ADULT AND name LIKE '%' || :query || '%' ORDER BY sortIndex LIMIT :limit")
    suspend fun findMovies(playlistId: Long, query: String, limit: Int = 20): List<MovieEntity>

    @Query("SELECT * FROM series WHERE playlistId = :playlistId AND NOT $SERIES_GROUP_HIDDEN AND NOT $SERIES_ADULT AND name LIKE '%' || :query || '%' ORDER BY sortIndex LIMIT :limit")
    suspend fun findSeries(playlistId: Long, query: String, limit: Int = 20): List<SeriesEntity>

    /** Discussion #176: series whose name, cast, director, genre or plot has [query]; name matches first. */
    @Query(
        """SELECT * FROM series WHERE playlistId = :playlistId AND NOT $SERIES_GROUP_HIDDEN AND NOT $SERIES_ADULT
           AND (name LIKE '%' || :query || '%' OR castNames LIKE '%' || :query || '%' OR director LIKE '%' || :query || '%'
                OR genre LIKE '%' || :query || '%' OR plot LIKE '%' || :query || '%')
           ORDER BY (name LIKE '%' || :query || '%') DESC, sortIndex LIMIT :limit""",
    )
    suspend fun findSeriesInDetails(playlistId: Long, query: String, limit: Int = 20): List<SeriesEntity>

    /** [all] = every film outside hidden groups, else [category]'s; [query] "" = no filter; [sort] one of [VodSort] (the provider's order otherwise). */
    @Query(
        """SELECT * FROM movie WHERE playlistId = :playlistId AND (:all OR category IS :category) AND (NOT :all OR NOT $MOVIE_GROUP_HIDDEN) AND NOT $MOVIE_ADULT
           AND (:query = '' OR name LIKE '%' || :query || '%')
           ORDER BY CASE WHEN :sort = 1 THEN -IFNULL(addedAt, 0) ELSE 0 END,
                    CASE WHEN :sort = 2 THEN name END COLLATE NOCASE,
                    CASE WHEN :sort = 3 THEN -CAST(IFNULL(rating, 0) AS REAL) ELSE 0 END,
                    sortIndex""",
    )
    fun movies(playlistId: Long, all: Boolean, category: String?, query: String, sort: Int): PagingSource<Int, MovieEntity>

    /** Like [movies]; [genre] null = every genre; "newest" = the most recently updated. */
    @Query(
        """SELECT * FROM series WHERE playlistId = :playlistId AND (:all OR category IS :category) AND (NOT :all OR NOT $SERIES_GROUP_HIDDEN) AND NOT $SERIES_ADULT
           AND (:query = '' OR name LIKE '%' || :query || '%') AND (:genre IS NULL OR genre LIKE '%' || :genre || '%')
           ORDER BY CASE WHEN :sort = 1 THEN -IFNULL(lastModified, 0) ELSE 0 END,
                    CASE WHEN :sort = 2 THEN name END COLLATE NOCASE,
                    CASE WHEN :sort = 3 THEN -CAST(IFNULL(rating, 0) AS REAL) ELSE 0 END,
                    sortIndex""",
    )
    fun series(playlistId: Long, all: Boolean, category: String?, query: String, sort: Int = VodSort.PROVIDER, genre: String? = null): PagingSource<Int, SeriesEntity>

    @Query("SELECT genre FROM series WHERE playlistId = :playlistId AND genre IS NOT NULL AND genre != '' AND NOT $SERIES_GROUP_HIDDEN AND NOT $SERIES_ADULT")
    fun seriesGenreValues(playlistId: Long): Flow<List<String>>

    // --- Movies & Series home rows (each a few titles; a group's row asks only when it comes into view)
    @Query("SELECT * FROM movie WHERE playlistId = :playlistId AND addedAt IS NOT NULL AND NOT $MOVIE_GROUP_HIDDEN AND NOT $MOVIE_ADULT ORDER BY addedAt DESC LIMIT :limit")
    fun recentMovies(playlistId: Long, limit: Int): Flow<List<MovieEntity>>
    @Query("SELECT * FROM movie WHERE playlistId = :playlistId AND category IS :category AND NOT $MOVIE_ADULT ORDER BY sortIndex LIMIT :limit")
    fun moviesIn(playlistId: Long, category: String?, limit: Int): Flow<List<MovieEntity>>
    @Query("SELECT * FROM series WHERE playlistId = :playlistId AND category IS :category AND NOT $SERIES_ADULT ORDER BY sortIndex LIMIT :limit")
    fun seriesIn(playlistId: Long, category: String?, limit: Int): Flow<List<SeriesEntity>>
    @Query(
        """SELECT m.* FROM movie m JOIN vod_mark k ON k.playlistId = m.playlistId AND k.itemKey = 'movie:' || m.streamId
           WHERE m.playlistId = :playlistId AND k.kind = :kind ORDER BY k.addedAt DESC""",
    )
    fun markedMovies(playlistId: Long, kind: Int): Flow<List<MovieEntity>>
    @Query(
        """SELECT s.* FROM series s JOIN vod_mark k ON k.playlistId = s.playlistId AND k.itemKey = 'series:' || s.seriesId
           WHERE s.playlistId = :playlistId AND k.kind = :kind ORDER BY k.addedAt DESC""",
    )
    fun markedSeries(playlistId: Long, kind: Int): Flow<List<SeriesEntity>>
    /** Series for the top of the Series tab: with a picture, most recently updated first. */
    @Query("SELECT * FROM series WHERE playlistId = :playlistId AND backdrop IS NOT NULL AND NOT $SERIES_GROUP_HIDDEN AND NOT $SERIES_ADULT ORDER BY IFNULL(lastModified, 0) DESC, sortIndex LIMIT :limit")
    fun heroSeries(playlistId: Long, limit: Int): Flow<List<SeriesEntity>>

    // Keep provider order even when SQLite chooses the category index after the playback columns were added.
    @Query("SELECT * FROM movie WHERE playlistId = :playlistId AND name LIKE '%' || :name || '%' AND NOT $MOVIE_GROUP_HIDDEN AND NOT $MOVIE_ADULT ORDER BY sortIndex LIMIT 20")
    suspend fun moviesNamedLike(playlistId: Long, name: String): List<MovieEntity>
    @Query("SELECT * FROM series WHERE playlistId = :playlistId AND name LIKE '%' || :name || '%' AND NOT $SERIES_GROUP_HIDDEN AND NOT $SERIES_ADULT LIMIT 20")
    suspend fun seriesNamedLike(playlistId: Long, name: String): List<SeriesEntity>

    @Query("SELECT * FROM movie WHERE playlistId = :playlistId AND streamId = :streamId") suspend fun movie(playlistId: Long, streamId: Long): MovieEntity?
    @Query("SELECT * FROM series WHERE playlistId = :playlistId AND seriesId = :seriesId") suspend fun seriesItem(playlistId: Long, seriesId: Long): SeriesEntity?

    // --- Watch progress
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveProgress(p: WatchProgressEntity)
    @Query("SELECT * FROM watch_progress WHERE playlistId = :playlistId AND itemKey = :itemKey") suspend fun progress(playlistId: Long, itemKey: String): WatchProgressEntity?
    @Query("SELECT * FROM watch_progress WHERE playlistId = :playlistId AND itemKey IN (:keys)") fun progressFor(playlistId: Long, keys: List<String>): Flow<List<WatchProgressEntity>>

    /**
     * Started but not finished, newest first; one entry per series: its latest episode, also when finished since
     * [finishedSince] (the card then offers the next one). A card taken off the row (vod_mark kind 3, a series by
     * its key) stays away until watched again.
     */
    @Query(
        """SELECT * FROM watch_progress w WHERE w.playlistId = :playlistId
           AND ((w.finished = 0 AND w.positionMs > 0) OR (w.finished = 1 AND w.seriesId IS NOT NULL AND w.updatedAt >= :finishedSince))
           AND (w.seriesId IS NULL OR w.itemKey = (SELECT w2.itemKey FROM watch_progress w2 WHERE w2.playlistId = w.playlistId AND w2.seriesId = w.seriesId ORDER BY w2.updatedAt DESC LIMIT 1))
           AND NOT EXISTS (SELECT 1 FROM vod_mark k WHERE k.playlistId = w.playlistId AND k.itemKey = IFNULL('series:' || w.seriesId, w.itemKey) AND k.kind = 3 AND k.addedAt >= w.updatedAt)
           ORDER BY w.updatedAt DESC LIMIT 40""",
    )
    fun continueWatching(playlistId: Long, finishedSince: Long): Flow<List<WatchProgressEntity>>

    @Query("DELETE FROM watch_progress WHERE playlistId = :playlistId") suspend fun clearProgress(playlistId: Long)
    @Query("SELECT * FROM watch_progress WHERE playlistId = :playlistId AND seriesId = :seriesId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun lastProgressOfSeries(playlistId: Long, seriesId: Long): WatchProgressEntity?

    // --- My list, favorites, per-title memory, online answers
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun addMark(m: VodMarkEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun addMarksBlocking(marks: List<VodMarkEntity>)
    @Query("SELECT streamId AS id, name, category FROM movie WHERE playlistId = :playlistId") fun movieNamesBlocking(playlistId: Long): List<TitleName>
    @Query("SELECT seriesId AS id, name, category FROM series WHERE playlistId = :playlistId") fun seriesNamesBlocking(playlistId: Long): List<TitleName>
    @Query("DELETE FROM vod_mark WHERE playlistId = :playlistId AND kind = 5 AND itemKey != 'adult:hidden'") fun clearAdultBlocking(playlistId: Long)
    @Query("DELETE FROM vod_mark WHERE playlistId = :playlistId AND itemKey = :itemKey AND kind = :kind") suspend fun removeMark(playlistId: Long, itemKey: String, kind: Int)
    @Query("DELETE FROM vod_mark WHERE playlistId = :playlistId AND kind = :kind AND itemKey LIKE :prefix || '%'") suspend fun removeMarks(playlistId: Long, kind: Int, prefix: String)
    @Query("SELECT COUNT(*) > 0 FROM vod_mark WHERE playlistId = :playlistId AND itemKey = :itemKey AND kind = :kind") fun isMarked(playlistId: Long, itemKey: String, kind: Int): Flow<Boolean>
    @Query("SELECT * FROM vod_mark WHERE playlistId = :playlistId AND kind = :kind ORDER BY addedAt DESC") fun marks(playlistId: Long, kind: Int): Flow<List<VodMarkEntity>>
    @Query("SELECT * FROM title_pref WHERE playlistId = :playlistId AND titleKey = :titleKey") suspend fun pref(playlistId: Long, titleKey: String): TitlePrefEntity?
    @Query("SELECT * FROM title_pref WHERE playlistId = :playlistId") fun prefs(playlistId: Long): Flow<List<TitlePrefEntity>>
    @Upsert suspend fun savePref(p: TitlePrefEntity)

    /** Series the viewer watches whose provider added episodes after they last watched or opened them. */
    @Query(
        """SELECT s.seriesId FROM series s
           JOIN (SELECT seriesId, MAX(updatedAt) AS at FROM watch_progress WHERE playlistId = :playlistId AND seriesId IS NOT NULL GROUP BY seriesId) w
             ON w.seriesId = s.seriesId
           LEFT JOIN title_pref t ON t.playlistId = s.playlistId AND t.titleKey = 'series:' || s.seriesId
           WHERE s.playlistId = :playlistId AND s.lastModified IS NOT NULL AND s.lastModified > MAX(w.at, IFNULL(t.seenAt, 0))""",
    )
    fun seriesWithNewEpisodes(playlistId: Long): Flow<List<Long>>
    @Query("DELETE FROM vod_mark WHERE playlistId = :playlistId") suspend fun clearMarks(playlistId: Long)
    @Query("DELETE FROM title_pref WHERE playlistId = :playlistId") suspend fun clearPrefs(playlistId: Long)
    @Query("SELECT * FROM meta_cache WHERE kind = :kind AND query = :query") suspend fun cached(kind: String, query: String): MetaCacheEntity?
    @Upsert suspend fun cache(e: MetaCacheEntity)
    @Query("DELETE FROM meta_cache WHERE kind = :kind AND query LIKE :prefix || '%'") suspend fun uncache(kind: String, prefix: String)
    @Query("DELETE FROM meta_cache WHERE kind = :kind AND query NOT IN (SELECT query FROM meta_cache WHERE kind = :kind ORDER BY fetchedAt DESC LIMIT :keep)")
    suspend fun keepNewest(kind: String, keep: Int)
    /** Film details kept before [before], but not those of films on My list (vod_mark kind 0), which stay. */
    @Query(
        """DELETE FROM meta_cache WHERE kind = 'xtream_vod_info' AND fetchedAt < :before AND NOT EXISTS
           (SELECT 1 FROM vod_mark k WHERE k.kind = 0 AND k.playlistId || '|' || substr(k.itemKey, 7) = meta_cache.query AND k.itemKey LIKE 'movie:%')""",
    )
    suspend fun dropOldFilmDetails(before: Long)
}

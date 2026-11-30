package app.tiviate.data

import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.LibraryGroup
import app.tiviate.data.db.MovieEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.VodMarkEntity
import app.tiviate.data.db.WatchProgressEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Movies & Series groups the viewer hid: gone from the rows, the grid and search; My list and Continue watching keep their titles. */
@RunWith(AndroidJUnit4::class)
class HiddenLibraryGroupsTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()
    private val repo = LibraryRepository(db, OkHttpClient())
    private val vod = db.vod()

    @After
    fun tearDown() = db.close()

    /** Films Alpha (Action), Delta (Drama), Omega (no group); series Crime Show (Crime), Comedy Show (Comedy). */
    private suspend fun seed(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.XTREAM, xtreamServer = "http://h", xtreamUser = "u", xtreamPass = "p"))
        vod.upsertMoviesBlocking(
            listOf(Triple(1L, "Alpha", "Action"), Triple(2L, "Delta", "Drama"), Triple(3L, "Omega", null)).map { (id, name, group) ->
                MovieEntity(pid, id, name, group, null, null, "mp4", addedAt = 40 - id * 10, sortIndex = id.toInt(), syncStamp = 1)
            },
        )
        vod.upsertSeriesBlocking(
            listOf(Triple(7L, "Crime Show", "Crime"), Triple(8L, "Comedy Show", "Comedy")).map { (id, name, group) ->
                SeriesEntity(pid, id, name, group, null, null, null, group, null, id.toInt(), 1, backdrop = "b$id")
            },
        )
        return pid
    }

    private suspend fun <T : Any> names(source: PagingSource<Int, T>, name: (T) -> String) =
        (source.load(PagingSource.LoadParams.Refresh(null, 100, false)) as PagingSource.LoadResult.Page).data.map(name)

    @Test
    fun aHiddenGroupLeavesTheRowsTheGridAndSearch() = runBlocking {
        val pid = seed()
        vod.addMark(VodMarkEntity(pid, "movie:1", LibraryRepository.MY_LIST, 1))
        vod.saveProgress(WatchProgressEntity(pid, "movie:1", "Alpha", null, 60_000, 600_000, 1))
        repo.setGroupsHidden(pid, series = false, names = listOf("Action"), hidden = true)

        assertEquals(listOf("Drama", null), vod.movieCategories(pid).first().map { it.name })
        assertEquals(listOf("Delta", "Omega"), names(vod.movies(pid, true, null, "", 0)) { it.name })
        assertEquals(listOf("Delta", "Omega"), vod.recentMovies(pid, 20).first().map { it.name })
        assertEquals(listOf("Delta", "Omega"), vod.moviesNamedLike(pid, "a").map { it.name })
        assertEquals(listOf("Delta", "Omega"), names(vod.movies(pid, true, null, "a", 0)) { it.name })
        // What the viewer picked keeps it.
        assertEquals(listOf("Alpha"), vod.markedMovies(pid, LibraryRepository.MY_LIST).first().map { it.name })
        assertEquals(listOf("movie:1"), repo.continueWatching(pid).first().map { it.progress.itemKey })
        assertEquals(
            listOf(LibraryGroup("Action", 1, true), LibraryGroup("Drama", 1, false), LibraryGroup(null, 1, false)),
            repo.groups(pid, series = false).first(),
        )

        repo.setGroupsHidden(pid, series = false, names = listOf("Action"), hidden = false)
        assertEquals(listOf("Action", "Drama", null), vod.movieCategories(pid).first().map { it.name })
        assertEquals(listOf("Alpha", "Delta", "Omega"), names(vod.movies(pid, true, null, "", 0)) { it.name })
    }

    @Test
    fun seriesGroupsAreTheirOwn() = runBlocking {
        val pid = seed()
        repo.setGroupsHidden(pid, series = true, names = listOf("Crime", "Drama"), hidden = true)

        assertEquals(listOf("Comedy"), vod.seriesCategories(pid).first().map { it.name })
        assertEquals(listOf("Comedy Show"), names(vod.series(pid, true, null, "")) { it.name })
        assertEquals(listOf("Comedy Show"), vod.heroSeries(pid, 6).first().map { it.name })
        assertEquals(listOf("Comedy Show"), vod.seriesNamedLike(pid, "Show").map { it.name })
        assertEquals(listOf("Comedy"), vod.seriesGenreValues(pid).first())
        assertEquals("a series group named like a film group hides no films", listOf("Action", "Drama", null), vod.movieCategories(pid).first().map { it.name })
    }

    @Test
    fun filmsWithoutAGroupCanBeHidden() = runBlocking {
        val pid = seed()
        repo.setGroupsHidden(pid, series = false, names = listOf(null), hidden = true)
        assertEquals(listOf("Action", "Drama"), vod.movieCategories(pid).first().map { it.name })
        assertEquals(listOf("Alpha", "Delta"), names(vod.movies(pid, true, null, "", 0)) { it.name })
    }

    @Test
    fun hideAllIsOneTransaction() = runBlocking {
        val pid = seed()
        // A write that fails half-way (made to here) must leave every group as it was.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TEMP TRIGGER no_drama BEFORE INSERT ON vod_mark WHEN NEW.itemKey = 'mcat:Drama' BEGIN SELECT RAISE(ABORT, 'test'); END",
        )
        assertTrue(runCatching { repo.setGroupsHidden(pid, series = false, names = listOf("Action", "Drama", null), hidden = true) }.isFailure)
        assertEquals(listOf(false, false, false), repo.groups(pid, series = false).first().map { it.hidden })
    }

    @Test
    fun theMainSearchFindsFilmsAndSeriesOutsideHiddenGroups() = runBlocking {
        val pid = seed()
        assertEquals(listOf("Alpha", "Delta", "Omega"), vod.findMovies(pid, "a").map { it.name })
        assertEquals(listOf("Crime Show", "Comedy Show"), vod.findSeries(pid, "show").map { it.name })
        repo.setGroupsHidden(pid, series = false, names = listOf("Action"), hidden = true)
        repo.setGroupsHidden(pid, series = true, names = listOf("Comedy"), hidden = true)
        assertEquals(listOf("Delta", "Omega"), vod.findMovies(pid, "a").map { it.name })
        assertEquals(listOf("Crime Show"), vod.findSeries(pid, "show").map { it.name })
    }
}

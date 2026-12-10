package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.MovieEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Movies & Series groups in the viewer's own order (Reddit, WillingObscurity). */
@RunWith(AndroidJUnit4::class)
class LibraryGroupOrderTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()
    private val repo = LibraryRepository(db, OkHttpClient())
    private val vod = db.vod()

    @After
    fun tearDown() = db.close()

    /** Films in Action, Drama and no group (provider order); series in Crime, Comedy. */
    private suspend fun seed(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.XTREAM, xtreamServer = "http://h", xtreamUser = "u", xtreamPass = "p"))
        vod.upsertMoviesBlocking(
            listOf(Triple(1L, "Alpha", "Action"), Triple(2L, "Delta", "Drama"), Triple(3L, "Omega", null)).map { (id, name, group) ->
                MovieEntity(pid, id, name, group, null, null, "mp4", addedAt = null, sortIndex = id.toInt(), syncStamp = 1)
            },
        )
        vod.upsertSeriesBlocking(
            listOf(Triple(7L, "Crime Show", "Crime"), Triple(8L, "Comedy Show", "Comedy")).map { (id, name, group) ->
                SeriesEntity(pid, id, name, group, null, null, null, null, null, id.toInt(), 1)
            },
        )
        return pid
    }

    @Test
    fun groupsComeInTheViewersOrderEverywhere() = runBlocking {
        val pid = seed()
        repo.reorderGroups(pid, series = false, ordered = listOf(null, "Drama", "Action"))

        assertEquals(listOf(null, "Drama", "Action"), vod.movieCategories(pid).first().map { it.name })
        assertEquals(listOf(null, "Drama", "Action"), repo.groups(pid, series = false).first().map { it.name })
        assertEquals("series keep the provider's order", listOf("Crime", "Comedy"), vod.seriesCategories(pid).first().map { it.name })
    }

    @Test
    fun aHiddenGroupKeepsItsPlaceAndANewGroupComesLast() = runBlocking {
        val pid = seed()
        repo.reorderGroups(pid, series = true, ordered = listOf("Comedy", "Crime"))
        repo.setGroupsHidden(pid, series = true, names = listOf("Comedy"), hidden = true)
        assertEquals(listOf("Crime"), vod.seriesCategories(pid).first().map { it.name })
        repo.setGroupsHidden(pid, series = true, names = listOf("Comedy"), hidden = false)
        assertEquals(listOf("Comedy", "Crime"), vod.seriesCategories(pid).first().map { it.name })

        vod.upsertSeriesBlocking(listOf(SeriesEntity(pid, 9L, "Kids Show", "Kids", null, null, null, null, null, 0, 1)))
        assertEquals("a group the provider adds later goes after the sorted ones", listOf("Comedy", "Crime", "Kids"), vod.seriesCategories(pid).first().map { it.name })
    }

    @Test
    fun resetGivesTheProvidersOrderBack() = runBlocking {
        val pid = seed()
        repo.reorderGroups(pid, series = false, ordered = listOf("Drama", null, "Action"))
        repo.resetGroupOrder(pid, series = false)
        assertEquals(listOf("Action", "Drama", null), vod.movieCategories(pid).first().map { it.name })
    }
}

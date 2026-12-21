package app.tiviate.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.MetaCacheEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.sync.SyncHarness
import app.tiviate.data.sync.text
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** What Movies & Series keep in the database: film details, and the episodes of series on My list. */
@RunWith(AndroidJUnit4::class)
class LibraryCacheTest {
    private val h = SyncHarness()
    private val repo = LibraryRepository(h.db, h.http)
    private val day = 24 * 3_600_000L

    @After
    fun tearDown() = h.close()

    private fun account(): PlaylistEntity = runBlocking {
        val id = h.db.playlists().insert(PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"))
        h.db.playlists().get(id)!!
    }

    private fun film(streamId: Long, plot: String) {
        h.routes["/player_api.php?username=u&password=p&action=get_vod_info&vod_id=$streamId"] = { text("""{"info":{"plot":"$plot"}}""") }
    }

    /** Pretends the film's details were kept [age] ago. */
    private suspend fun age(p: PlaylistEntity, streamId: Long, age: Long) {
        val row = h.db.vod().cached(LibraryRepository.VOD_INFO, "${p.id}|$streamId")!!
        h.db.vod().cache(MetaCacheEntity(row.kind, row.query, row.json, System.currentTimeMillis() - age))
    }

    @Test
    fun filmDetailsAreKeptAWeek() = runBlocking {
        val p = account()
        film(1, "Old")
        assertEquals("Old", repo.movieDetails(p, 1).plot)
        film(1, "New")
        assertEquals("kept", "Old", repo.movieDetails(p, 1).plot)
        age(p, 1, 8 * day)
        assertEquals("asked again after a week", "New", repo.movieDetails(p, 1).plot)
        assertEquals(2, h.server.requestCount)
    }

    @Test
    fun aFilmOnMyListKeepsItsDetails() = runBlocking {
        val p = account()
        film(1, "Old")
        repo.toggleMark(p.id, "movie:1", LibraryRepository.MY_LIST)
        film(1, "New")
        age(p, 1, 30 * day)
        assertEquals("Old", repo.movieDetails(p, 1).plot)
        assertEquals(1, h.server.requestCount)
    }

    @Test
    fun offlineAsksNoProvider() = runBlocking {
        val p = account()
        film(1, "Plot")
        assertEquals(null, repo.movieDetails(p, 1, offline = true).plot)
        assertEquals(0, h.server.requestCount)
        repo.movieDetails(p, 1)
        age(p, 1, 30 * day)
        assertEquals("old details beat none", "Plot", repo.movieDetails(p, 1, offline = true).plot)
        assertEquals(1, h.server.requestCount)
    }

    @Test
    fun oldFilmDetailsGoButMyListsStay() = runBlocking {
        val p = account()
        film(1, "One"); film(2, "Two"); film(3, "Three")
        repo.toggleMark(p.id, "movie:1", LibraryRepository.MY_LIST)
        repo.movieDetails(p, 2)
        age(p, 1, 30 * day)
        age(p, 2, 30 * day)
        repo.movieDetails(p, 3) // a new one clears the old
        org.junit.Assert.assertNotNull(h.db.vod().cached(LibraryRepository.VOD_INFO, "${p.id}|1"))
        assertEquals(null, h.db.vod().cached(LibraryRepository.VOD_INFO, "${p.id}|2"))
    }

    @Test
    fun aSeriesWithoutADateIsAskedAgainAfterADay() = runBlocking {
        val p = account()
        h.db.vod().upsertSeriesBlocking(listOf(SeriesEntity(p.id, 9, "Show", "Drama", null, null, null, null, null, 1, 1, lastModified = null)))
        h.routes["/player_api.php?username=u&password=p&action=get_series_info&series_id=9"] = {
            text("""{"info":{},"episodes":{"1":[{"id":"901","episode_num":1,"title":"One","container_extension":"mp4"}]}}""")
        }
        repo.toggleMark(p.id, "series:9", LibraryRepository.MY_LIST)
        repo.seriesInfo(p, 9)
        assertEquals("kept", 1, h.server.requestCount)
        val row = h.db.vod().cached(LibraryRepository.SERIES_INFO, "${p.id}|9|null")!!
        h.db.vod().cache(row.copy(fetchedAt = System.currentTimeMillis() - 2 * day))
        repo.seriesInfo(p, 9)
        assertEquals("asked again", 2, h.server.requestCount)
    }
}

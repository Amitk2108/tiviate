package app.tiviate.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.MovieEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.sync.SyncHarness
import app.tiviate.data.sync.text
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** What the film player tells Trakt and Simkl: the plain title and year, TMDB/IMDb ids with a TMDB key, never a recording. */
@RunWith(AndroidJUnit4::class)
class TrackedMediaTest {
    private val h = SyncHarness()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = SettingsStore.forFile(File(context.filesDir, "tracked-${System.nanoTime()}.preferences_pb"))
    private val meta = MetaRepository(h.db, h.http, settings, "test")
    private val library = LibraryRepository(h.db, h.http)
    private val tmdbBefore = MetaEndpoints.tmdb

    @After
    fun tearDown() {
        MetaEndpoints.tmdb = tmdbBefore
        h.close()
    }

    private fun playlist(): Long = runBlocking {
        h.db.playlists().insert(PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"))
    }

    @Test
    fun aFilmGoesByItsPlainTitleAndYear() = runBlocking {
        val pid = playlist()
        val play = library.moviePlay(h.db.playlists().get(pid)!!, MovieEntity(pid, 7, "EN | Carrie (2013) [4K]", null, null, null, "mp4", null, 0, 1), 0)
        assertEquals(Media("Carrie", 2013), mediaOf(play, h.db, library, meta))
    }

    @Test
    fun aFilmWithoutAYearInItsNameTakesTheProvidersKeptDetails() = runBlocking {
        val pid = playlist()
        val p = h.db.playlists().get(pid)!!
        h.routes["/player_api.php"] = { text("""{"info":{"releasedate":"1995-12-15","plot":"x"},"movie_data":{"stream_id":8}}""") }
        library.movieDetails(p, 8) // the film's page asked once
        h.routes.clear() // the player doesn't ask the provider again
        val play = library.moviePlay(p, MovieEntity(pid, 8, "Heat", null, null, null, "mp4", null, 0, 1), 0)
        assertEquals(Media("Heat", 1995), mediaOf(play, h.db, library, meta))
    }

    @Test
    fun anEpisodeGoesAsItsSeriesWithTheSeasonAndNumber() = runBlocking {
        val pid = playlist()
        val p = h.db.playlists().get(pid)!!
        h.db.vod().upsertSeriesBlocking(listOf(SeriesEntity(pid, 9, "Breaking Bad", "Drama", null, null, null, null, "2008", 1, 1)))
        val e = app.tiviate.core.xtream.XtreamEpisode(901, 1, 3, "...And the Bag's in the River", "mkv", null, null, null)
        val play = library.episodePlay(p, 9, "Breaking Bad", e, null, 0)
        assertEquals(Media("Breaking Bad", 2008, show = true, season = 1, episode = 3), mediaOf(play, h.db, library, meta))
    }

    @Test
    fun withATmdbKeyTheIdsGoToo() = runBlocking {
        val pid = playlist()
        settings.update { it.copy(tmdbKey = "key") }
        MetaEndpoints.tmdb = h.url("/tmdb").trimEnd('/')
        h.routes["/tmdb/search/movie"] = { text("""{"results":[{"id":133805,"title":"Carrie","release_date":"2013-10-18"}]}""") }
        h.routes["/tmdb/movie/133805"] = { text("""{"id":133805,"imdb_id":"tt1939659","overview":"x"}""") }
        val play = library.moviePlay(h.db.playlists().get(pid)!!, MovieEntity(pid, 7, "Carrie (2013)", null, null, null, "mp4", null, 0, 1), 0)
        assertEquals(Media("Carrie", 2013, 133805, "tt1939659"), mediaOf(play, h.db, library, meta))
    }

    @Test
    fun recordingsAndDownloadsAreNotSent() = runBlocking {
        val pid = playlist()
        assertNull(mediaOf(VodPlay(pid, "recording:5", "News", null, "file:///x.ts"), h.db, library, meta))
        assertNull("an episode whose series is gone", mediaOf(VodPlay(pid, "episode:1", "X · S1 E1 · Y", null, "u", seriesId = 77, season = 1, episode = 1), h.db, library, meta))
    }
}

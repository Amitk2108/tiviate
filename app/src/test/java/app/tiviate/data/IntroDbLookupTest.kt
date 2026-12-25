package app.tiviate.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.meta.Segment
import app.tiviate.data.sync.SyncHarness
import app.tiviate.data.sync.text
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Skip intro times from IntroDB: asked only when turned on, by the series' IMDb id from TMDB, and kept. */
@RunWith(AndroidJUnit4::class)
class IntroDbLookupTest {
    private val h = SyncHarness()
    private val settings = SettingsStore.forFile(File.createTempFile("settings", ".preferences_pb").apply { delete() })
    private val meta = MetaRepository(h.db, h.http, settings, "Tiviate-test")
    private var introDbAsked = 0

    @Before
    fun setUp() {
        MetaEndpoints.tmdb = h.url("/tmdb")
        MetaEndpoints.introDb = h.url("/introdb")
        h.routes["/tmdb/search/tv"] = { text("""{"results":[{"id":1396,"name":"Breaking Bad","first_air_date":"2008-01-20"}]}""") }
        h.routes["/tmdb/tv/1396"] = { text("""{"id":1396,"external_ids":{"imdb_id":"tt0903747"}}""") }
        h.routes["/introdb/segments?imdb_id=tt0903747&season=1&episode=2"] = {
            introDbAsked++
            text("""{"imdb_id":"tt0903747","intro":{"start_ms":61000,"end_ms":118000},"recap":null,"outro":{"start_sec":2700,"end_sec":2800}}""")
        }
    }

    @After
    fun tearDown() {
        MetaEndpoints.tmdb = "https://api.themoviedb.org/3"
        MetaEndpoints.introDb = "https://api.introdb.app"
        h.close()
    }

    @Test
    fun offByDefaultNothingIsSent() = runBlocking {
        settings.update { it.copy(tmdbKey = "k") }
        assertNull(meta.episodeSegments("Breaking Bad", 2008, 1, 2))
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun turnedOnTheEpisodesTimesComeByImdbIdAndAreKept() = runBlocking {
        settings.update { it.copy(tmdbKey = "k", introDb = true) }
        val s = meta.episodeSegments("Breaking Bad", 2008, 1, 2)!!
        assertEquals(Segment(61_000, 118_000), s.intro)
        assertNull(s.recap)
        assertEquals(Segment(2_700_000, 2_800_000), s.outro)
        meta.episodeSegments("Breaking Bad", 2008, 1, 2)
        assertEquals("kept, not asked again", 1, introDbAsked)
    }

    @Test
    fun withoutATmdbKeyTheSeriesCantBeFound() = runBlocking {
        settings.update { it.copy(introDb = true) }
        assertNull(meta.episodeSegments("Breaking Bad", 2008, 1, 2))
        assertEquals(0, h.server.requestCount)
    }
}

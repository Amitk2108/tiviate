package app.tiviate.core.m3u

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reddit (pruebasa, Expensive-Elk3791): the films of an M3U playlist belong in Movies & Series. */
class M3uTitlesTest {
    @Test
    fun channelsAreNoTitles() {
        for (link in listOf("http://h/live/u/p/1.ts", "http://h/u/p/1", "http://h/a.m3u8", "http://h/live/1.m3u8?file=a.mp4", "rtsp://h/cam", "http://h/movie/list")) {
            assertNull(link, M3uTitles.of("News S01E02", link))
        }
    }

    @Test
    fun aPanelsFilmKeepsItsNumberOnlyInItsOwnList() {
        val own = M3uTitles.of("Sintel (2010)", "http://h:8080/movie/u/p/501.mkv", ownPanel = true)!!
        assertEquals(501L, own.id)
        assertTrue(own.inPanel)
        assertNull(own.series)
        val a = M3uTitles.of("Sintel", "http://h:8080/movie/u/p/501.mkv")!!
        assertEquals("a new password changes nothing", a.id, M3uTitles.of("Sintel", "http://h:8080/movie/u/other/501.mkv")!!.id)
        assertNotEquals("another panel's 501", a.id, M3uTitles.of("Sintel", "http://k:8080/movie/u/p/501.mkv")!!.id)
    }

    @Test
    fun aFilmFileIsAFilmWithOrWithoutAToken() {
        val film = M3uTitles.of("Sintel", "https://files.tv/films/Sintel.MP4?sig=1")!!
        assertFalse(film.inPanel)
        assertEquals(film.id, M3uTitles.of("Sintel", "https://files.tv/films/Sintel.MP4?sig=2")!!.id)
    }

    @Test
    fun episodesTellTheirSeriesSeasonAndNumber() {
        fun of(name: String) = M3uTitles.of(name, "http://h/series/u/p/9.mp4")!!.let { listOf(it.series, it.season, it.episode, it.title) }
        assertEquals(listOf("Dark", 1, 2, "Lies"), of("Dark S01 E02 - Lies"))
        assertEquals(listOf("Dark (2017)", 2, 10, ""), of("Dark (2017) - S02E10"))
        assertEquals(listOf("La casa", 1, 3, ""), of("La casa T1 EP3"))
        assertEquals(listOf("Lost", 4, 5, "The Constant"), of("Lost 4x05 The Constant"))
        assertEquals("no number: a series of one", listOf("Special", 1, 1, ""), of("Special"))
        assertEquals(M3uTitles.of("Dark S01E01", "http://h/a.mkv")!!.seriesId, M3uTitles.of("DARK S02E01", "http://h/b.mkv")!!.seriesId)
        assertNull("a panel's film stays a film", M3uTitles.of("Area S1E1", "http://h/movie/u/p/9.mp4")!!.series)
        assertNull("a resolution is no episode", M3uTitles.of("Sintel 1920x1080", "http://h/s.mkv")!!.series)
    }
}

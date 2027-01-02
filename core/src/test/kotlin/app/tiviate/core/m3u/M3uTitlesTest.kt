package app.tiviate.core.m3u

import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reddit (pruebasa, Expensive-Elk3791): the films of an M3U playlist belong in Movies & Series. */
class M3uTitlesTest {
    private fun clearKeyEntry(): M3uEntry {
        val entries = mutableListOf<M3uEntry>()
        M3uParser.parse(Buffer().writeUtf8("""
            #EXTM3U
            #EXTINF:-1 group-title="Filmy | Cinema",Test film
            #KODIPROP:inputstream.adaptive.manifest_type=mpd
            #KODIPROP:inputstream.adaptive.license_type=org.w3.clearkey
            #KODIPROP:inputstream.adaptive.license_key=${"00".repeat(16)}:${"11".repeat(16)}
            https://cdn.example/manifest?id=1
        """.trimIndent())) { entries += it }
        return entries.single()
    }

    @Test
    fun clearKeyFilmsAndEpisodesUseExplicitLabelsEvenWithoutAnExtension() {
        val film = clearKeyEntry()
        val movie = M3uTitles.ofClearKeyVod(film)!!
        assertNull(movie.series)
        assertFalse(movie.inPanel)
        assertEquals(movie, M3uTitles.ofClearKeyVod(film.copy(url = film.url + "&token=2")))
        val episode = film.copy(groupTitle = "Seriály | Drama", name = "Test S02E03 - Díl", url = "https://cdn.example/manifest?id=2")
        val title = M3uTitles.ofClearKeyVod(episode)!!
        assertNotEquals(movie.id, title.id)
        assertEquals(listOf("Test", 2, 3, "Díl"), listOf(title.series, title.season, title.episode, title.title))
        assertEquals(title, M3uTitles.ofClearKeyVod(episode.copy(groupTitle = "VOD")))
        assertEquals("Test film", M3uTitles.ofClearKeyVod(film.copy(groupTitle = "Series"))!!.series)
        assertNull(M3uTitles.ofClearKeyVod(film.copy(groupTitle = "Movies"))!!.series)
        assertEquals(movie.copy(explicitVod = true), M3uTitles.ofClearKeyVod(film.copy(groupTitle = "Cinema", attrs = mapOf("type" to "movie"))))
        assertEquals(title.copy(explicitVod = true), M3uTitles.ofClearKeyVod(episode.copy(groupTitle = "Drama", attrs = mapOf("tvg-type" to "series"))))
    }

    @Test
    fun clearKeyPanelLinksRetainTheExistingPanelIdsAndTypes() {
        val movie = clearKeyEntry().copy(groupTitle = null, url = "https://tv.example/movie/u/p/42.mpd?token=1")
        val episode = movie.copy(url = "https://tv.example/series/u/p/43.mpd", name = "Test S01E02")
        assertEquals(M3uTitle(42L, true), M3uTitles.ofClearKeyVod(movie, ownPanel = true))
        assertEquals(M3uTitle(43L, true, "Test", 1, 2), M3uTitles.ofClearKeyVod(episode, ownPanel = true))
        assertEquals(M3uTitles.of(movie.name, movie.url), M3uTitles.ofClearKeyVod(movie))
    }

    @Test
    fun dashAndDrmAloneNeverMarkAChannelAsVod() {
        val film = clearKeyEntry().copy(url = "https://cdn.example/test.mpd")
        assertNull(M3uTitles.of(film.name, film.url))
        for (group in listOf(null, "Live TV", "Movies HD", "FilmyPlus", "Cinema")) {
            assertNull(M3uTitles.ofClearKeyVod(film.copy(groupTitle = group, name = "News S01E02")))
        }
        assertNull(M3uTitles.ofClearKeyVod(film.copy(attrs = mapOf("type" to "live"))))
        assertNull(M3uTitles.ofClearKeyVod(film.copy(url = "https://tv.example/live/u/p/1.mpd")))
        assertNull(M3uTitles.ofClearKeyVod(film.copy(drmScheme = "widevine")))
        assertNull(M3uTitles.ofClearKeyVod(film.copy(drmLicense = "https://example.test/license")))
        assertNull(M3uTitles.ofClearKeyVod(film.copy(drmLicense = null)))
        assertNull(M3uTitles.ofClearKeyVod(film.copy(drmLicense = "invalid")))
    }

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

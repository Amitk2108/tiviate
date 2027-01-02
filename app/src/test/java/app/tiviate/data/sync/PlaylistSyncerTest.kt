package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistSyncerTest {

    private val h = SyncHarness()

    @After
    fun tearDown() = h.close()

    private fun m3u(token: String, includeThird: Boolean = true) = buildString {
        appendLine("""#EXTM3U url-tvg="${h.url("/epg.xml.gz")}"""")
        appendLine("""#EXTINF:-1 tvg-id="news.one" tvg-logo="http://logo/n1.png" group-title="News",News One HD""")
        appendLine("http://h/live/1.m3u8?token=$token")
        appendLine("""#EXTINF:-1 group-title="Sports",Sport Two""")
        appendLine("#EXTVLCOPT:http-user-agent=Special/1")
        appendLine("http://h/live/2.m3u8?token=$token")
        if (includeThird) {
            appendLine("""#EXTINF:-1 group-title="Sports",Sport Three""")
            appendLine("http://h/live/3.m3u8?token=$token")
        }
    }

    private suspend fun addM3u(): Long =
        h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))

    @Test
    fun m3uUrlSyncInsertsChannelsAndDetectsEpg() = runBlocking {
        h.routes["/list.m3u"] = { text(m3u("a")) }
        val id = addM3u()
        val result = h.playlistSyncer().sync(id)
        assertEquals(3, result.channels)
        val channels = h.db.channels().allInPlaylist(id)
        assertEquals(listOf("News One HD", "Sport Two", "Sport Three"), channels.map { it.name })
        assertEquals(listOf(1, 2, 3), channels.map { it.number })
        assertEquals("Special/1", channels[1].userAgent)
        assertEquals("http://logo/n1.png", channels[0].logoUrl)
        assertEquals("quality family and rank (GitHub #202)", "news one" to 3, channels[0].qualityFamily to channels[0].qualityRank)
        val playlist = h.db.playlists().get(id)!!
        assertEquals(h.url("/epg.xml.gz"), playlist.detectedEpgUrl)
        assertEquals(h.now, playlist.lastSyncAt)
        assertEquals(null, playlist.lastError)
    }

    @Test
    fun resyncKeepsFavoritesWhenUrlTokensRotate() = runBlocking {
        h.routes["/list.m3u"] = { text(m3u("a")) }
        val id = addM3u()
        h.playlistSyncer().sync(id)
        val sport = h.db.channels().allInPlaylist(id).first { it.name == "Sport Two" }
        h.db.favorites().toggle(id, sport.stableKey, nowMs = 1)

        h.routes["/list.m3u"] = { text(m3u("b")) }
        h.now += 1_000
        h.playlistSyncer().sync(id)
        val favs = h.db.favorites().favoriteChannels(id).first()
        assertEquals(listOf("Sport Two"), favs.map { it.name })
        assertTrue(favs.single().streamUrl.endsWith("token=b"))
    }

    @Test
    fun resyncDeletesRemovedChannels() = runBlocking {
        h.routes["/list.m3u"] = { text(m3u("a")) }
        val id = addM3u()
        h.playlistSyncer().sync(id)
        h.routes["/list.m3u"] = { text(m3u("a", includeThird = false)) }
        h.now += 1_000
        h.playlistSyncer().sync(id)
        assertEquals(listOf("News One HD", "Sport Two"), h.db.channels().allInPlaylist(id).map { it.name })
    }

    @Test
    fun syncLargePlaylistStreamsInBatches() = runBlocking {
        val big = buildString {
            appendLine("#EXTM3U")
            for (i in 1..20_000) {
                appendLine("""#EXTINF:-1 tvg-id="id$i" group-title="G${i % 40}",Channel $i""")
                appendLine("http://h/s/$i.ts")
            }
        }
        h.routes["/list.m3u"] = { text(big) }
        val id = addM3u()
        var lastProgress = 0
        val result = h.playlistSyncer().sync(id) { lastProgress = it }
        assertEquals(20_000, result.channels)
        assertEquals(20_000, h.db.channels().count(id))
        assertEquals(20_000, lastProgress)
    }

    /** A viewer's email: a channel's own HLS link ("works in any web browser") added as an M3U link becomes that channel. */
    @Test
    fun aStreamLinkAddedAsAPlaylistIsOneChannel() = runBlocking {
        h.routes["/list.m3u"] = { text("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:BANDWIDTH=3576662,CODECS=\"avc1.100.32,mp4a.40.2\",RESOLUTION=1280x720\nchunklist_w1012958341.m3u8\n") }
        val id = addM3u()
        assertEquals(1, h.playlistSyncer().sync(id).channels)
        val channel = h.db.channels().allInPlaylist(id).single()
        assertEquals("P", channel.name)
        assertEquals(h.url("/list.m3u"), channel.streamUrl)
    }

    @Test
    fun anEmptyOrHtmlAnswerKeepsTheChannelsAndTheirSetUp() = runBlocking {
        h.routes["/list.m3u"] = { text(m3u("a")) }
        val id = addM3u()
        h.playlistSyncer().sync(id)
        val first = h.db.channels().allInPlaylist(id).first()
        h.db.channels().setHidden(id, listOf(first.stableKey), true)
        // The provider serves an "account expired" page, then an empty body, instead of the playlist.
        val page = "<!DOCTYPE html>\n<html><body>Account expired. <a href=\"https://provider.example/renew\">Renew</a></body></html>"
        for (body in listOf(page, "")) {
            h.routes["/list.m3u"] = { text(body) }
            assertTrue(runCatching { h.playlistSyncer().sync(id) }.isFailure)
            assertEquals(3, h.db.channels().count(id))
            assertTrue("set-up kept", h.db.channels().byKey(id, first.stableKey)!!.hidden)
            assertNotNull(h.db.playlists().get(id)!!.lastError)
        }
    }

    @Test
    fun xtreamWithoutItsGroupListKeepsTheGroups() = runBlocking {
        val streams = """[{"name":"A","stream_id":1,"category_id":"1"},{"name":"B","stream_id":2,"category_id":"2"}]"""
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = {
            text("""[{"category_id":"1","category_name":"News"},{"category_id":"2","category_name":"Sports"}]""")
        }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = { text(streams) }
        h.routes["/player_api.php?username=u&password=p"] = { text("""{"user_info":{"auth":1,"allowed_output_formats":["ts"]}}""") }
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"),
        )
        h.playlistSyncer().sync(id)
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = { text("""{"error":"busy"}""") }
        assertTrue(runCatching { h.playlistSyncer().sync(id) }.isFailure)
        assertEquals(setOf("News", "Sports"), h.db.channels().allInPlaylist(id).map { it.groupName }.toSet())
    }

    @Test
    fun failedDownloadReportsErrorAndKeepsOldChannels() = runBlocking {
        h.routes["/list.m3u"] = { text(m3u("a")) }
        val id = addM3u()
        h.playlistSyncer().sync(id)
        h.routes["/list.m3u"] = { text("gone", code = 500) }
        try {
            h.playlistSyncer().sync(id)
            fail("expected failure")
        } catch (e: SyncException) {
            assertTrue(e.message!!.contains("500"))
        }
        assertEquals(3, h.db.channels().count(id))
        assertNotNull(h.db.playlists().get(id)!!.lastError)
    }

    private fun panelApi() {
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = { text("""[{"category_id":"1","category_name":"News"}]""") }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = {
            text("""[{"num":1,"name":"News One HD","stream_id":5,"stream_icon":"","epg_channel_id":"news.one","category_id":"1","tv_archive":0}]""")
        }
        h.routes["/player_api.php?username=u&password=p"] = { text("""{"user_info":{"auth":1,"status":"Active","allowed_output_formats":["ts"]}}""") }
    }

    /** A panel refuses its get.php link (HTTP 884, as real panels do): the channels come through player_api.php. */
    @Test
    fun refusedPanelM3uLinkLoadsThroughTheApi() = runBlocking {
        h.routes["/get.php"] = { text("", code = 884) }
        panelApi()
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/get.php?username=u&password=p&type=m3u_plus&output=ts")),
        )
        assertEquals(1, h.playlistSyncer().sync(id).channels)
        val ch = h.db.channels().allInPlaylist(id).single()
        val server = h.url("/").trimEnd('/')
        assertEquals("$server/live/u/p/5.ts", ch.streamUrl)
        assertEquals("News", ch.groupName)
        assertTrue("keys as the M3U would give them: ${ch.stableKey}", ch.stableKey.startsWith("t:news.one|"))
        assertEquals(null, h.db.playlists().get(id)!!.lastError)
    }

    /** A get.php link answering with an HTML page loads through the API as well. */
    @Test
    fun panelM3uLinkWithAnErrorPageLoadsThroughTheApi() = runBlocking {
        h.routes["/get.php"] = { text("<html>blocked</html>") }
        panelApi()
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/get.php?username=u&password=p")),
        )
        assertEquals(1, h.playlistSyncer().sync(id).channels)
    }

    /** Both refuse: the error names both, and the stored channels stay. */
    @Test
    fun panelM3uLinkAndApiBothFailingReportBoth() = runBlocking {
        h.routes["/get.php"] = { text("", code = 884) }
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/get.php?username=u&password=p")),
        )
        try {
            h.playlistSyncer().sync(id)
            fail("expected failure")
        } catch (e: SyncException) {
            assertTrue(e.message!!, e.message!!.contains("884") && e.message!!.contains("API"))
        }
    }

    @Test
    fun xtreamSyncBuildsHlsUrlsWhenOnlyM3u8AllowedAndUsesCategories() = runBlocking {
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = {
            text("""[{"category_id":"11","category_name":"Hindi Entertainment"},{"category_id":"7","category_name":"Sports"}]""")
        }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = {
            text(
                """[{"num":1,"name":"Colors HD","stream_id":6775,"stream_icon":"http://i/c.png","epg_channel_id":"144","category_id":"11","tv_archive":0},
                   {"num":2,"name":"Sports 1","stream_id":"12","stream_icon":"","epg_channel_id":"","category_id":7,"tv_archive":"1","tv_archive_duration":"7"}]""",
            )
        }
        h.routes["/player_api.php?username=u&password=p"] = {
            text("""{"user_info":{"auth":1,"status":"Active","exp_date":"1795360633","max_connections":"1","allowed_output_formats":["m3u8"]}}""")
        }
        val server = h.url("/").trimEnd('/')
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = server, xtreamUser = "u", xtreamPass = "p"),
        )
        val result = h.playlistSyncer().sync(id)
        assertEquals(2, result.channels)
        val ch = h.db.channels().allInPlaylist(id)
        assertEquals("$server/live/u/p/6775.m3u8", ch[0].streamUrl)
        assertEquals("Hindi Entertainment", ch[0].groupName)
        assertEquals("Sports", ch[1].groupName)
        assertEquals("x:6775", ch[0].stableKey)
        assertEquals("144", ch[0].tvgId)
        assertEquals(7, ch[1].catchupDays)
        assertEquals("archive channels use Xtream timeshift links", listOf(null, "xc"), ch.map { it.catchupType })
        assertEquals("$server/xmltv.php?username=u&password=p", h.db.playlists().get(id)!!.detectedEpgUrl)
    }

    /** The server doesn't answer, a backup address does: the channels load from it and it becomes the server. */
    @Test
    fun xtreamTriesTheBackupAddressesWhenTheServerIsDown() = runBlocking {
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = { text("""[{"category_id":"1","category_name":"News"}]""") }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = {
            text("""[{"num":1,"name":"News 1","stream_id":5,"stream_icon":"","epg_channel_id":"","category_id":"1","tv_archive":0}]""")
        }
        h.routes["/player_api.php?username=u&password=p"] = { text("""{"user_info":{"auth":1,"status":"Active","allowed_output_formats":["ts"]}}""") }
        val down = java.net.ServerSocket(0).use { "http://127.0.0.1:${it.localPort}" } // closed again: nothing answers there
        val backup = h.url("/").trimEnd('/')
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = down, xtreamUser = "u", xtreamPass = "p", xtreamBackupServers = "http://127.0.0.1:1, $backup"),
        )
        assertEquals(1, h.playlistSyncer().sync(id).channels)
        assertEquals("$backup/live/u/p/5.ts", h.db.channels().allInPlaylist(id).single().streamUrl)
        val p = h.db.playlists().get(id)!!
        assertEquals("the answering address is the server now", backup, p.xtreamServer)
        assertEquals("the old one waits as a backup", listOf(down, "http://127.0.0.1:1"), app.tiviate.core.xtream.XtreamServers.parse(p.xtreamBackupServers))
    }

    @Test
    fun xtreamUnauthorizedFails() = runBlocking {
        h.routes["/player_api.php"] = { text("""{"user_info":{"auth":0}}""") }
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "bad"),
        )
        try {
            h.playlistSyncer().sync(id)
            fail("expected failure")
        } catch (e: SyncException) {
            assertTrue(e.message!!.contains("login", ignoreCase = true))
        }
    }

    @Test
    fun xtreamNumbersFollowListOrderWhenProviderRepeatsNum() = runBlocking {
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = { text("[]") }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = {
            text("""[{"num":2,"name":"A","stream_id":1},{"num":2,"name":"B","stream_id":2},{"num":4,"name":"C","stream_id":3}]""")
        }
        h.routes["/player_api.php?username=u&password=p"] = { text("""{"user_info":{"auth":1,"allowed_output_formats":["m3u8"]}}""") }
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"),
        )
        h.playlistSyncer().sync(id)
        assertEquals(listOf(1, 2, 3), h.db.channels().allInPlaylist(id).map { it.number })
    }

    @Test
    fun xtreamGroupsFollowTheProvidersCategoryOrder() = runBlocking {
        // The provider lists its categories News, Sports, Movies, but its first channel is a movie.
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = {
            text("""[{"category_id":"1","category_name":"News"},{"category_id":"2","category_name":"Sports"},{"category_id":"3","category_name":"Movies"}]""")
        }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = {
            text(
                """[{"name":"Film 1","stream_id":1,"category_id":"3"},{"name":"Match","stream_id":2,"category_id":"2"},
                   {"name":"Headlines","stream_id":3,"category_id":"1"},{"name":"Film 2","stream_id":4,"category_id":"3"}]""",
            )
        }
        h.routes["/player_api.php?username=u&password=p"] = { text("""{"user_info":{"auth":1,"allowed_output_formats":["ts"]}}""") }
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"),
        )
        h.playlistSyncer().sync(id)
        assertEquals(listOf("News", "Sports", "Movies"), h.db.channels().categories(id).first().map { it.name })
        // Inside a group the provider's channel order stays.
        assertEquals(listOf("Film 1", "Film 2"), h.db.channels().allInPlaylist(id).filter { it.groupName == "Movies" }.sortedBy { it.sortIndex }.map { it.name })
    }

    private fun ftsDocuments(): Int =
        h.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM channel_fts_docsize").use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun resyncUpdatesRowsInPlaceKeepingIdsGuideLinksAndSearchIndex() = runBlocking {
        h.routes["/list.m3u"] = { text(m3u("a")) }
        val id = addM3u()
        h.playlistSyncer().sync(id)
        val before = h.db.channels().allInPlaylist(id)
        val news = before.first { it.name == "News One HD" }
        h.db.channels().setEpg(news.id, "9:news.one", "http://epg/n1.png") // as left by the last guide sync

        h.routes["/list.m3u"] = { text(m3u("b")) }
        repeat(3) {
            h.now += 1_000
            h.playlistSyncer().sync(id)
        }

        val after = h.db.channels().allInPlaylist(id)
        assertEquals("rows keep their ids, so lists don't rebuild", before.map { it.id }, after.map { it.id })
        val newsAfter = after.first { it.name == "News One HD" }
        assertEquals("guide link survives until the guide relinks", "9:news.one", newsAfter.epgRef)
        assertEquals("http://epg/n1.png", newsAfter.logoFallback)
        assertTrue(newsAfter.streamUrl.endsWith("token=b"))
        assertEquals("no orphaned search entries", 3, ftsDocuments())
    }

    /** A channel listed twice (two links, multi-source) and one more channel; no tvg-chno anywhere. */
    private fun repeatedM3u(token: String) = buildString {
        appendLine("#EXTM3U")
        appendLine("""#EXTINF:-1 tvg-id="news.one" group-title="News",News One HD""")
        appendLine("http://h/live/1.m3u8?token=$token")
        appendLine("""#EXTINF:-1 tvg-id="news.one" group-title="News",News One HD""")
        appendLine("http://h/live/1b.m3u8?token=$token")
        appendLine("""#EXTINF:-1 group-title="Sports",Sport Two""")
        appendLine("http://h/live/2.m3u8?token=$token")
    }

    @Test
    fun repeatsKeepTheirOwnNumbersWhenTheSettingIsOff() = runBlocking {
        h.routes["/list.m3u"] = { text(repeatedM3u("a")) }
        val id = addM3u()
        h.playlistSyncer().sync(id)
        val channels = h.db.channels().allInPlaylist(id)
        assertEquals(listOf("News One HD", "News One HD", "Sport Two"), channels.map { it.name })
        assertEquals(listOf(1, 2, 3), channels.map { it.number })
    }

    @Test
    fun oneNumberForRepeatsNumbersTheDistinctChannelsOnly() = runBlocking {
        h.routes["/list.m3u"] = { text(repeatedM3u("a")) }
        val id = addM3u()
        h.playlistSyncer(oneNumberForRepeats = true).sync(id)
        val channels = h.db.channels().allInPlaylist(id)
        assertEquals(listOf("News One HD", "News One HD", "Sport Two"), channels.map { it.name })
        assertEquals("the repeat is the same channel: it keeps the first link's number", listOf(1, 1, 2), channels.map { it.number })
    }

    /** imd-tv idea (0.7.4): with "Tidier channel names", plain letters and the separator rows hidden; off, as before. */
    @Test
    fun tidierNamesArePlainAndSeparatorsHidden() = runBlocking {
        h.routes["/list.m3u"] = {
            text("#EXTM3U\n#EXTINF:-1 group-title=\"UK\",##### UK SPORTS #####\nhttp://x/sep\n#EXTINF:-1 group-title=\"UK\",ⓋⒾⓅ Sky Sports ᴿᴬᵂ\nhttp://x/1\n")
        }
        val id = addM3u()
        h.playlistSyncer(plainNames = true).sync(id)
        val channels = h.db.channels().allInPlaylist(id)
        assertEquals(listOf("##### UK SPORTS #####", "VIP Sky Sports RAW"), channels.map { it.name })
        assertEquals(listOf(true, false), channels.map { it.hidden })
        assertEquals("the playlist's own name is kept", "ⓋⒾⓅ Sky Sports ᴿᴬᵂ", channels[1].originalName)
    }

    /** imd-tv idea (0.7.4): What to load. Live TV off (a films-only account): no channels, and no error. */
    private fun withFilms(token: String = "a") = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXTINF:-1 group-title=\"News\",News One\nhttp://h/live/u/$token/1.ts")
        appendLine("#EXTINF:-1 tvg-logo=\"http://logo/s.png\" group-title=\"Films\",Sintel (2010)\nhttp://h/movie/u/$token/501.mkv")
        appendLine("#EXTINF:-1 group-title=\"Crime\",Dark S01 E01\nhttp://h/series/u/$token/22.mp4")
        appendLine("#EXTINF:-1 group-title=\"Crime\",Dark S01 E02 - Lies\nhttp://h/series/u/$token/23.mp4")
        appendLine("#EXTINF:-1 group-title=\"Mine\",Holiday\n#EXTVLCOPT:http-user-agent=Special/1\nhttp://files/holiday.mp4")
        appendLine("#EXTINF:-1 group-title=\"News\",News Two\nhttp://h/live/u/$token/2.ts")
    }

    @Test
    fun clearKeyStaysWithTheCorrectMovieAndEpisodeAcrossRefresh() = runBlocking {
        val kid = "01".repeat(16)
        val key = "02".repeat(16)
        val otherKey = "03".repeat(16)
        fun list(licence: String) = """
            #EXTM3U
            #EXTINF:-1 type="movie" group-title="Cinema",Film
            #KODIPROP:inputstream.adaptive.license_type=org.w3.clearkey
            #KODIPROP:inputstream.adaptive.license_key=$kid:$licence
            #KODIPROP:inputstream.adaptive.manifest_type=mpd
            #KODIPROP:inputstream.adaptive.stream_headers=User-Agent=VodAgent&Referer=https%3A%2F%2Ftv.example%2F
            https://cdn.example/film?token=short
            #EXTINF:-1 type="series" group-title="Drama",Test S01E01
            #KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|$kid:$otherKey
            episodes/episode1.mpd
            #EXTINF:-1 type="series" group-title="Drama",Test S01E02
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=$kid:$key
            https://cdn.example/episode2.mpd
            #EXTINF:-1 type="live" group-title="Movies",Cinema TV
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=$kid:$key
            https://cdn.example/live.mpd
            #EXTINF:-1 group-title="Cinema",Plain
            https://tv.example/movie/demo/demo/2.mp4
        """.trimIndent()
        h.routes["/list.m3u"] = { text(list(key)) }
        val id = addM3u()
        assertEquals(1, h.playlistSyncer().sync(id).channels)
        val live = h.db.channels().allInPlaylist(id).single()
        assertEquals("Cinema TV", live.name)
        assertEquals("clearkey", live.drmScheme)
        val library = app.tiviate.data.LibraryRepository(h.db, h.http)
        val p = h.db.playlists().get(id)!!
        val movie = h.db.vod().findMovies(id, "Film").single()
        val play = library.moviePlay(p, movie, 45_000)
        assertEquals("Cinema", movie.category)
        assertEquals(45_000L, play.startAtMs)
        assertEquals("https://cdn.example/film?token=short", play.url)
        assertEquals("VodAgent", play.userAgent)
        assertEquals("mpd", play.playback?.manifestType)
        assertEquals("Referer: https://tv.example/", play.playback?.headers)
        assertEquals("$kid:$key", play.playback?.drmLicense)
        assertTrue(!play.toString().contains(key))
        assertEquals(null, h.db.vod().findMovies(id, "Plain").single().playback)
        val s = h.db.vod().findSeries(id, "Test").single()
        val first = library.seriesInfo(p, s.seriesId).episodes.first { it.episode == 1 }
        val episode = library.episodePlay(p, s.seriesId, s.name, first, null, 2_000)
        assertEquals(h.url("/episodes/episode1.mpd"), episode.url)
        assertEquals("$kid:$otherKey", episode.playback?.drmLicense)
        assertEquals("$kid:$key", library.nextEpisode(episode)?.playback?.drmLicense)
        h.routes["/list.m3u"] = { text(list(otherKey)) }
        h.now += 1_000
        h.playlistSyncer().sync(id)
        assertEquals("$kid:$otherKey", h.db.vod().movie(id, movie.streamId)?.playback?.drmLicense)
    }

    /** Reddit (pruebasa, Expensive-Elk3791): the films of an M3U playlist were on Live TV only, never in Movies & Series. */
    @Test
    fun anM3uPlaylistsFilmsAndSeriesGoToMoviesAndSeries() = runBlocking {
        h.routes["/list.m3u"] = { text(withFilms()) }
        val id = addM3u()
        assertEquals(3, h.playlistSyncer().sync(id).channels)
        val channels = h.db.channels().allInPlaylist(id)
        assertEquals("a film file may be a channel too", listOf("News One" to 1, "Holiday" to 5, "News Two" to 6), channels.map { it.name to it.number })
        assertEquals(listOf("Films", "Mine"), h.db.vod().movieCategories(id).first().map { it.name })

        val library = app.tiviate.data.LibraryRepository(h.db, h.http)
        val p = h.db.playlists().get(id)!!
        val sintel = h.db.vod().findMovies(id, "Sintel").single()
        assertEquals("http://logo/s.png", sintel.poster)
        assertEquals("http://h/movie/u/a/501.mkv", library.moviePlay(p, sintel, 0).url)
        library.moviePlay(p, h.db.vod().findMovies(id, "Holiday").single(), 0).let { assertEquals("http://files/holiday.mp4" to "Special/1", it.url to it.userAgent) }
        val dark = h.db.vod().findSeries(id, "Dark").single()
        val episodes = library.seriesInfo(p, dark.seriesId).episodes
        assertEquals(listOf(1 to 1, 1 to 2), episodes.map { it.season to it.episode }.sortedBy { it.second })
        assertEquals("http://h/series/u/a/23.mp4", library.episodePlay(p, dark.seriesId, dark.name, episodes.first { it.title == "Lies" }, null, 0).url)

        // The library update that follows leaves them; a new password keeps the titles, a dropped one goes.
        LibrarySyncer(h.db, h.http).sync(id)
        h.now += 1_000
        h.routes["/list.m3u"] = { text(withFilms("b").replace(Regex("#EXTINF[^\n]*Holiday\n.*\n.*\n"), "")) }
        h.playlistSyncer().sync(id)
        assertEquals("http://h/movie/u/b/501.mkv", h.db.vod().movie(id, sintel.streamId)?.extension)
        assertEquals(2, h.db.vod().libraryCount(id).first())
        assertEquals(2, h.db.vod().listEpisodes(id, dark.seriesId).size)
    }

    /** What the viewer set up on Live TV stays there: a favourite film, a hidden group (whose films don't show in Movies), Movies off. */
    @Test
    fun filmsTheViewerSetUpOnLiveTvStayThere() = runBlocking {
        h.routes["/list.m3u"] = { text(withFilms()) }
        val id = addM3u()
        h.db.playlists().update(h.db.playlists().get(id)!!.copy(loadMovies = false))
        h.playlistSyncer().sync(id)
        assertEquals("Movies off: as channels", listOf("News One", "Sintel (2010)", "Holiday", "News Two"), h.db.channels().allInPlaylist(id).map { it.name })
        h.db.favorites().toggle(id, h.db.channels().allInPlaylist(id)[1].stableKey, nowMs = 1)
        h.db.organise().putGroupPref(app.tiviate.data.db.GroupPrefEntity(id, "Crime", hidden = true))
        h.db.playlists().update(h.db.playlists().get(id)!!.copy(loadMovies = true))
        h.now += 1_000
        h.playlistSyncer().sync(id)
        assertEquals(
            listOf("News One", "Sintel (2010)", "Dark S01 E01", "Dark S01 E02 - Lies", "Holiday", "News Two"),
            h.db.channels().allInPlaylist(id).map { it.name },
        )
        assertEquals(listOf("Sintel (2010)"), h.db.favorites().favoriteChannels(id).first().map { it.name })
        assertEquals("the favourite is in Movies too", 1, h.db.vod().findMovies(id, "Sintel").size)
        assertTrue("a hidden group's series aren't", h.db.vod().findSeries(id, "Dark").isEmpty())
    }

    /** A list of films only isn't "no channels"; with Live TV off the films still load. */
    @Test
    fun aListOfFilmsOnlyLoads() = runBlocking {
        h.routes["/list.m3u"] = { text("#EXTM3U\n#EXTINF:-1,Sintel\nhttp://h/movie/u/p/501.mkv\n") }
        val id = addM3u()
        assertEquals(0, h.playlistSyncer().sync(id).channels)
        assertEquals(1, h.db.vod().libraryCount(id).first())
        h.db.playlists().update(h.db.playlists().get(id)!!.copy(loadLive = false))
        h.routes["/list.m3u"] = { text(withFilms()) }
        h.now += 1_000
        h.playlistSyncer().sync(id)
        assertEquals(0, h.db.channels().allInPlaylist(id).size)
        assertEquals("two films and a series", 3, h.db.vod().libraryCount(id).first())
    }

    @Test
    fun liveTvTurnedOffKeepsNoChannels() = runBlocking {
        h.routes["/list.m3u"] = { text(repeatedM3u("a")) }
        val id = addM3u()
        h.playlistSyncer().sync(id)
        h.db.playlists().update(h.db.playlists().get(id)!!.copy(loadLive = false))
        assertEquals(0, h.playlistSyncer().sync(id).channels)
        assertEquals(emptyList<String>(), h.db.channels().allInPlaylist(id).map { it.name })
    }
}

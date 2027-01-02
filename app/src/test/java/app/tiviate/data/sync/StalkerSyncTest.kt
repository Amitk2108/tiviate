package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.stalker.StalkerLinks
import app.tiviate.data.stalker.StalkerPortal
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** A Stalker portal playlist: its channels in their genres, and a fresh link from the portal when one plays. */
@RunWith(AndroidJUnit4::class)
class StalkerSyncTest {
    private val h = SyncHarness()
    private val portal = StalkerPortal(h.http)
    private val syncer = PlaylistSyncer(h.db, h.http, openLocal = { error("unused") }, clock = { h.now }, stalker = portal)
    private var tokens = 0

    @After
    fun tearDown() = h.close()

    private fun answer(js: String) = MockResponse().setBody("""{"js":$js}""")

    private fun portalAnswers() {
        h.routes["/portal.php?type=stb&action=handshake"] = { tokens++; answer("""{"token":"T$tokens"}""") }
        h.routes["/portal.php?type=stb&action=get_profile"] = { answer("""{"id":"1"}""") }
        h.routes["/portal.php?type=itv&action=get_genres"] = { answer("""[{"id":"*","title":"All"},{"id":"1","title":"News"},{"id":"2","title":"Sports"}]""") }
        h.routes["/portal.php?type=itv&action=get_all_channels"] = {
            answer(
                """{"total_items":2,"data":[
                {"id":"10","name":"Aurora News","number":"7","cmd":"ffmpeg http://localhost/ch/10_","logo":"/stalker_portal/misc/logos/10.png","tv_genre_id":"1","xmltv_id":"aurora.news"},
                {"id":"11","name":"Beacon Sports","number":"8","cmd":"ffrt http://localhost/ch/11_","logo":"http://img.tv/11.png","tv_genre_id":"2"}]}""",
            )
        }
    }

    private fun playlist(): Long = runBlocking {
        h.db.playlists().insert(PlaylistEntity(name = "Portal", type = PlaylistType.STALKER, url = h.url("/c/"), xtreamUser = "00:1A:79:00:00:01"))
    }

    /** Reddit (Himshah): portals that check the box's serial number and device ID get them with the box profile. */
    @Test
    fun theBoxSerialNumberAndDeviceIdGoWithTheProfile() = runBlocking {
        portalAnswers()
        val box = app.tiviate.data.stalker.StalkerBox.encode(" SN 1 ", "AB12")
        assertEquals("sn=SN+1&device_id=AB12", box)
        assertEquals("SN 1" to "AB12", app.tiviate.data.stalker.StalkerBox.decode(box))
        val id = h.db.playlists().insert(PlaylistEntity(name = "Portal", type = PlaylistType.STALKER, url = h.url("/c/"), xtreamUser = "00:1A:79:00:00:01", xtreamPass = box))
        syncer.sync(id)
        val profile = List(h.server.requestCount) { h.server.takeRequest().path.orEmpty() }.first { "action=get_profile" in it }
        assertTrue(profile, profile.contains("&sn=SN+1&device_id=AB12&device_id2=AB12&"))
    }

    /** GitHub #109: a portal with a login and password gets do_auth right after the handshake, with the token. */
    @Test
    fun aLoginAndPasswordGoToThePortalRightAfterTheHandshake() = runBlocking {
        portalAnswers()
        h.routes["/portal.php?type=stb&action=do_auth"] = { answer("true") }
        val box = app.tiviate.data.stalker.StalkerBox.encode("", "", login = " user ", password = "p@ss")
        assertEquals("user" to "p@ss", app.tiviate.data.stalker.StalkerBox.credentials(box))
        assertEquals("the box fields stay as they were", "" to "", app.tiviate.data.stalker.StalkerBox.decode(box))
        val id = h.db.playlists().insert(PlaylistEntity(name = "Portal", type = PlaylistType.STALKER, url = h.url("/c/"), xtreamUser = "00:1A:79:00:00:01", xtreamPass = box))
        syncer.sync(id)
        val requests = List(h.server.requestCount) { h.server.takeRequest() }
        val auth = requests.indexOfFirst { "action=do_auth" in it.path.orEmpty() }
        assertEquals("right after the handshake", 1, auth)
        assertTrue(requests[auth].path, requests[auth].path!!.contains("login=user&password=p%40ss"))
        assertEquals("Bearer T1", requests[auth].getHeader("Authorization"))
    }

    @Test
    fun aLoginThePortalRefusesSaysSo() = runBlocking {
        portalAnswers()
        h.routes["/portal.php?type=stb&action=do_auth"] = { answer("false") }
        h.routes["/server/load.php?type=stb&action=handshake"] = { answer("[]") }
        val box = app.tiviate.data.stalker.StalkerBox.encode("", "", login = "user", password = "wrong")
        val id = h.db.playlists().insert(PlaylistEntity(name = "Portal", type = PlaylistType.STALKER, url = h.url("/c/"), xtreamUser = "00:1A:79:00:00:01", xtreamPass = box))
        try {
            syncer.sync(id)
            fail("synced with a refused login")
        } catch (e: SyncException) {
            assertTrue(e.message, e.message!!.contains("username and password"))
        }
    }

    @Test
    fun withoutALoginThereIsNoDoAuth() = runBlocking {
        portalAnswers()
        syncer.sync(playlist())
        assertTrue(List(h.server.requestCount) { h.server.takeRequest().path.orEmpty() }.none { "do_auth" in it })
    }

    /** Report 656: a portal that gives nothing after the short profile gets all that a box's own page sends, in its order. */
    @Test
    fun aPortalThatGivesNothingGetsTheWholeProfileOnce() = runBlocking {
        portalAnswers()
        val channels = h.routes.getValue("/portal.php?type=itv&action=get_all_channels")
        var handshakes = 0
        h.routes["/portal.php?type=stb&action=handshake"] = { handshakes++; answer("""{"token":"T$handshakes","random":"r1"}""") }
        h.routes["/portal.php?type=itv&action=get_all_channels"] = { if (handshakes < 3) MockResponse().setBody("Authorization failed.") else channels() }
        syncer.sync(playlist())
        val profiles = List(h.server.requestCount) { h.server.takeRequest().path.orEmpty() }.filter { "action=get_profile" in it }
        assertEquals("the short one twice, then the whole one", listOf(false, false, true), profiles.map { "&ver=ImageDescription" in it && "metrics=" in it })
        assertTrue(profiles.last(), "auth_second_step=0" in profiles.last() && "r1" in profiles.last())
        h.routes["/portal.php?type=itv&action=create_link"] = { answer("""{"cmd":"ffmpeg http://s.tv/10.ts"}""") }
        portal.link(h.url("/c/"), "00:1A:79:00:00:01", "ffmpeg http://localhost/ch/10_", null)
        assertEquals("the session stays", 3, handshakes)
    }

    @Test
    fun aPortalThatWantsALoginOrRefusesTheBoxSaysSoInItsWords() = runBlocking {
        portalAnswers()
        h.routes["/portal.php?type=itv&action=get_all_channels"] = { MockResponse().setBody("Authorization failed.") }
        suspend fun reason(): String? = try { syncer.sync(playlist()); null } catch (e: SyncException) { e.message }
        h.routes["/portal.php?type=stb&action=get_profile"] = { answer("""{"status":2,"msg":"Login"}""") }
        assertTrue(reason().orEmpty().contains("username and password"))
        h.routes["/portal.php?type=stb&action=get_profile"] = { answer("""{"status":1,"msg":"Not paid<br>00:1A:79:00:00:01"}""") }
        assertEquals("The portal refused this box: Not paid •", reason())
        // GitHub #142: what is wrong stands in "msg" only.
        h.routes["/portal.php?type=stb&action=get_profile"] = {
            answer("""{"status":1,"msg":"device conflict - device_id mismatch","block_msg":"Your STB is damaged.<br>Call the provider."}""")
        }
        assertTrue(reason(), reason().orEmpty().contains("another Device ID (it says: \"Your STB is damaged. Call the provider.\")"))
        h.routes["/portal.php?type=stb&action=get_profile"] = { answer("""{"id":"1"}""") }
        assertTrue(reason().orEmpty().contains("MAC"))
    }

    @Test
    fun withoutASerialNumberTheProfileIsAsBefore() = runBlocking {
        portalAnswers()
        assertEquals(null, app.tiviate.data.stalker.StalkerBox.encode(" ", ""))
        syncer.sync(playlist())
        val profile = List(h.server.requestCount) { h.server.takeRequest().path.orEmpty() }.first { "action=get_profile" in it }
        assertTrue(profile, "sn=" !in profile && "device_id" !in profile)
    }

    @Test
    fun aPortalsChannelsLoadInTheirGenresWithTheirNumbers() = runBlocking {
        portalAnswers()
        val id = playlist()
        syncer.sync(id)
        val rows = h.db.channels().allInPlaylist(id)
        assertEquals(listOf("Aurora News", "Beacon Sports"), rows.map { it.name })
        assertEquals(listOf("News", "Sports"), rows.map { it.groupName })
        assertEquals(listOf(7, 8), rows.map { it.number })
        assertEquals(listOf("k:10", "k:11"), rows.map { it.stableKey })
        assertEquals("a path on the portal becomes a link", h.url("/stalker_portal/misc/logos/10.png"), rows[0].logoUrl)
        assertEquals("aurora.news", rows[0].tvgId)
        assertEquals(id to "ffmpeg http://localhost/ch/10_", StalkerLinks.parse(rows[0].streamUrl))
    }

    @Test
    fun playingAsksThePortalForAFreshLink() {
        portalAnswers()
        h.routes["/portal.php?type=itv&action=create_link"] = { answer("""{"id":"10","cmd":"ffmpeg http://edge.tv/live/10.ts?play_token=abc"}""") }
        assertEquals("http://edge.tv/live/10.ts?play_token=abc", portal.link(h.url("/c/"), "00:1A:79:00:00:01", "ffmpeg http://localhost/ch/10_", null))
    }

    @Test
    fun anExpiredTokenGetsOneNewHandshake() {
        portalAnswers()
        var calls = 0
        h.routes["/portal.php?type=itv&action=create_link"] = {
            calls++
            if (calls == 1) answer("\"Authorization failed.\"") else answer("""{"cmd":"ffmpeg http://edge.tv/live/10.ts?play_token=new"}""")
        }
        assertEquals("http://edge.tv/live/10.ts?play_token=new", portal.link(h.url("/c/"), "00:1A:79:00:00:01", "ffmpeg http://localhost/ch/10_", null))
        assertEquals(2, tokens)
    }

    /** GitHub #142: "one day no problem, next day the portal stops": yesterday's token refused with an HTTP error. */
    @Test
    fun aTokenRefusedWithAnErrorGetsOneNewHandshake() {
        portalAnswers()
        var refuse = false
        h.routes["/portal.php?type=itv&action=create_link"] = {
            if (refuse) { refuse = false; MockResponse().setResponseCode(403) } else answer("""{"cmd":"ffmpeg http://edge.tv/live/10.ts?play_token=t$tokens"}""")
        }
        fun link() = portal.link(h.url("/c/"), "00:1A:79:00:00:01", "ffmpeg http://localhost/ch/10_", null)
        assertEquals("http://edge.tv/live/10.ts?play_token=t1", link())
        refuse = true
        assertEquals("http://edge.tv/live/10.ts?play_token=t2", link())
        assertEquals(2, tokens)
    }

    /** The same, when the portal still answers but its links are refused: only an old session is given up. */
    @Test
    fun refusedLinksGiveUpAnOldSession() {
        portalAnswers()
        h.routes["/portal.php?type=itv&action=create_link"] = { answer("""{"cmd":"ffmpeg http://edge.tv/live/10.ts?play_token=t$tokens"}""") }
        fun link() = portal.link(h.url("/c/"), "00:1A:79:00:00:01", "ffmpeg http://localhost/ch/10_", null)
        link()
        portal.renew(h.url("/c/"), "00:1A:79:00:00:01", null)
        assertEquals("a young session stays", "http://edge.tv/live/10.ts?play_token=t1", link())
        portal.renew(h.url("/c/"), "00:1A:79:00:00:01", null, olderThanMs = 0)
        assertEquals("http://edge.tv/live/10.ts?play_token=t2", link())
    }

    @Test
    fun aMacThePortalDoesntKnowSaysSo() = runBlocking {
        h.routes["/portal.php?type=stb&action=handshake"] = { answer("[]") } // no token for this box
        h.routes["/server/load.php?type=stb&action=handshake"] = { answer("[]") }
        val id = playlist()
        try {
            syncer.sync(id)
            fail("synced without a token")
        } catch (e: SyncException) {
            assertTrue(e.message, e.message!!.contains("MAC"))
        }
    }

    /** GitHub #108: a portal's films (and an older portal's series among them) and its series list load into Movies & Series. */
    @Test
    fun aPortalsFilmsAndSeriesLoadIntoMoviesAndSeries() = runBlocking {
        portalAnswers()
        h.routes["/portal.php?type=vod&action=get_categories"] = { answer("""[{"id":"*","title":"All"},{"id":"3","title":"Action"}]""") }
        h.routes["/portal.php?type=vod&action=get_ordered_list&category=*&genre=*&sortby=added&p=1"] = {
            answer(
                """{"total_items":3,"max_page_items":2,"data":[
                {"id":"501","name":"Sintel","cmd":"/media/file_501.mpg","screenshot_uri":"/stalker_portal/screenshots/501.jpg","category_id":"3","rating_imdb":"7.5","added":"2024-03-01 18:30:00"},
                {"id":"502","name":"Old Show","cmd":"/media/file_502.mpg","category_id":"3","is_series":"1"}]}""",
            )
        }
        h.routes["/portal.php?type=vod&action=get_ordered_list&category=*&genre=*&sortby=added&p=2"] = {
            answer("""{"total_items":3,"max_page_items":2,"data":[{"id":"503","name":"Big Buck Bunny","cmd":"eyJ0eXBlIjoibW92aWUifQ==","screenshot_uri":"http://img.tv/503.jpg"}]}""")
        }
        h.routes["/portal.php?type=series&action=get_categories"] = { answer("""[{"id":"9","title":"Drama"}]""") }
        h.routes["/portal.php?type=series&action=get_ordered_list&category=*"] = {
            answer("""{"total_items":1,"max_page_items":14,"data":[{"id":"7","name":"Tears of Steel","category_id":"9","description":"Robots.","year":"2012"}]}""")
        }
        val id = playlist()
        assertEquals(4, LibrarySyncer(h.db, h.http, clock = { h.now }, stalker = portal).sync(id))
        val sintel = h.db.vod().movie(id, 501)!!
        assertEquals(listOf("Sintel", "Action", "7.5", "/media/file_501.mpg"), listOf(sintel.name, sintel.category, sintel.rating, sintel.extension))
        assertEquals("a path on the portal becomes a link", h.url("/stalker_portal/screenshots/501.jpg"), sintel.poster)
        assertEquals("a film on the second page", "Big Buck Bunny", h.db.vod().movie(id, 503)?.name)
        assertEquals("a series among the films is a series", null, h.db.vod().movie(id, 502))
        assertEquals("Action", h.db.vod().seriesItem(id, 502)?.category)
        val tears = h.db.vod().seriesItem(id, 7)!!
        assertEquals(listOf("Tears of Steel", "Drama", "Robots.", "2012"), listOf(tears.name, tears.category, tears.plot, tears.year))
        val p = h.db.playlists().get(id)!!
        val film = app.tiviate.data.LibraryRepository(h.db, h.http, portal).moviePlay(p, sintel, 0)
        assertEquals(StalkerLinks.Link(id, "vod", "/media/file_501.mpg", null, null, null), StalkerLinks.link(film.url))
        assertTrue("as a MAG box", film.userAgent!!.contains("MAG200"))
    }

    /** GitHub #108: a portal series' episodes come from its seasons; each plays by its season's command and its number. */
    @Test
    fun aPortalSeriesPlaysEachEpisodeByItsSeasonsCommandAndNumber() = runBlocking {
        portalAnswers()
        h.routes["/portal.php?type=series&action=get_ordered_list&movie_id=7"] = {
            answer("""{"total_items":2,"data":[{"id":"7:1","name":"Season 1","cmd":"eyJzZWFzb24iOjF9","series":[1,2]},{"id":"7:2","name":"Season 2","cmd":"eyJzZWFzb24iOjJ9","series":["1"]}]}""")
        }
        h.routes["/portal.php?type=vod&action=create_link"] = { answer("""{"cmd":"ffmpeg http://edge.tv/vod/7-2-1.mkv?token=t"}""") }
        val id = playlist()
        val p = h.db.playlists().get(id)!!
        val repo = app.tiviate.data.LibraryRepository(h.db, h.http, portal)
        val episodes = repo.seriesInfo(p, 7).episodes
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 1), episodes.map { it.season to it.episode })
        assertEquals("one id each", 3, episodes.map { it.id }.toSet().size)
        val link = StalkerLinks.link(repo.episodePlay(p, 7, "Tears of Steel", episodes.last(), null, 0).url)!!
        assertEquals(Triple("vod", "eyJzZWFzb24iOjJ9", 1), Triple(link.kind, link.cmd, link.episode))
        assertEquals("http://edge.tv/vod/7-2-1.mkv?token=t", portal.vodLink(h.url("/c/"), "00:1A:79:00:00:01", link.cmd, link.episode, null))
        val asked = List(h.server.requestCount) { h.server.takeRequest().path.orEmpty() }.last { "create_link" in it }
        assertTrue(asked, "type=vod" in asked && "&series=1&" in asked)
    }

    /** GitHub #111: an archived programme plays through the portal's own guide: the programme's id, then tv_archive's link. */
    @Test
    fun aPortalChannelsArchivePlaysThroughThePortalsGuide() = runBlocking {
        portalAnswers()
        h.routes["/portal.php?type=itv&action=get_all_channels"] = {
            answer("""{"total_items":1,"data":[{"id":"10","name":"Aurora News","number":"7","cmd":"ffmpeg http://localhost/ch/10_","tv_archive":"1","tv_archive_duration":"168"}]}""")
        }
        val start = 1_797_229_500L
        h.routes["/portal.php?type=epg&action=get_simple_data_table&ch_id=10"] = {
            answer(
                """{"total_items":2,"max_page_items":10,"data":[{"id":"554","start_timestamp":"${start - 3600}","stop_timestamp":"$start"},
                {"id":"555","start_timestamp":"${start + 60}","stop_timestamp":"${start + 3000}","mark_archive":"1"}]}""",
            )
        }
        h.routes["/portal.php?type=tv_archive&action=create_link&cmd=auto+%2Fmedia%2F555.mpg"] = { answer("""{"cmd":"ffmpeg http://edge.tv/archive/555.m3u8?token=a"}""") }
        val id = playlist()
        syncer.sync(id)
        val ch = h.db.channels().allInPlaylist(id).single()
        assertEquals("168 hours: 7 days", "stalker" to 7, ch.catchupType to ch.catchupDays)
        val url = app.tiviate.core.catchup.Catchup.urls(ch.catchupType, null, ch.streamUrl, start * 1000, (start + 3000) * 1000, (start + 9000) * 1000).single()
        val link = StalkerLinks.link(url)!!
        assertEquals(Triple("archive", "10", start), Triple(link.kind, link.channelId, link.startSec))
        assertEquals("the guide's programme a minute off is the one", "http://edge.tv/archive/555.m3u8?token=a",
            portal.archiveLink(h.url("/c/"), "00:1A:79:00:00:01", link.channelId!!, link.startSec!!, null))
    }

    /** Reddit, r/Tiviate: a portal's channels loaded but wouldn't play. Their streams go out as the MAG box the portal knows. */
    @Test
    fun aPortalChannelsStreamGoesOutAsAMagBox() {
        assertTrue(StalkerLinks.userAgent(StalkerLinks.of(7, "ffmpeg http://localhost/ch/1_"))!!.contains("MAG200"))
        assertEquals("any other link keeps the usual User-Agent", null, StalkerLinks.userAgent("http://provider.example/live/1.ts"))
    }
}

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

    /** Reddit, r/Tiviate: a portal's channels loaded but wouldn't play. Their streams go out as the MAG box the portal knows. */
    @Test
    fun aPortalChannelsStreamGoesOutAsAMagBox() {
        assertTrue(StalkerLinks.userAgent(StalkerLinks.of(7, "ffmpeg http://localhost/ch/1_"))!!.contains("MAG200"))
        assertEquals("any other link keeps the usual User-Agent", null, StalkerLinks.userAgent("http://provider.example/live/1.ts"))
    }
}

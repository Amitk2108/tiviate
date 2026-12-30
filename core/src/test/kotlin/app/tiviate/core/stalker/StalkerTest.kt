package app.tiviate.core.stalker

import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A Stalker (Ministra) portal, read the way MAG set-top boxes do: addresses, MAC, and the portal's answers. */
class StalkerTest {

    /** GitHub #142: the portal's guide for every channel (get_epg_info); programmes without a title or a length are left out. */
    @Test
    fun thePortalsGuideIsReadForEveryChannel() {
        val json = """{"js":{"data":{"100":[{"id":"1","name":"News","descr":"","start_timestamp":"1000","stop_timestamp":2000},""" +
            """{"name":"No length","start_timestamp":"5","stop_timestamp":"5"},{"name":"","start_timestamp":"1","stop_timestamp":"9"}],"101":[]}}}"""
        assertEquals(listOf("100" to StalkerGuideEntry("News", null, 1000, 2000)), StalkerJson.guide(Buffer().writeUtf8(json)))
        assertEquals("a portal without a guide", emptyList<Pair<String, StalkerGuideEntry>>(), StalkerJson.guide(Buffer().writeUtf8("""{"js":{"data":[]}}""")))
        assertNull(StalkerJson.guide(Buffer().writeUtf8("""<html>""")))
    }

    private fun src(json: String) = Buffer().writeUtf8(json)

    /** GitHub #142: a channel's day of the portal's guide keeps the programmes' names, for the archive's earlier days. */
    @Test
    fun aChannelsDayOfTheGuideKeepsItsNames() {
        val page = StalkerJson.programmes(src("""{"js":{"total_items":2,"max_page_items":14,"data":[
            {"id":"7","name":" Evening News ","descr":"Headlines.","start_timestamp":"1000","stop_timestamp":"2000","mark_archive":"1"},
            {"id":"8","name":"","start_timestamp":2000,"stop_timestamp":3000,"mark_archive":0}]}}"""))
        assertEquals(
            listOf(StalkerProgramme("7", 1000, 2000, true, "Evening News", "Headlines."), StalkerProgramme("8", 2000, 3000, false, null, null)),
            page.items,
        )
        assertEquals(2, page.total)
    }

    /** Report #150: what a stream link looks like, for reports, with no login, MAC, id or token in it. */
    @Test
    fun aLinksShapeHidesEverythingPersonal() {
        assertEquals(
            "ffmpeg · http://procdnnet.eu:80 /•/live.php?mac=•&stream=•&extension=ts&play_token=•",
            StalkerUrls.shape("ffmpeg http://procdnnet.eu/play/live.php?mac=00:1A:79:12:34:56&stream=1234&extension=ts&play_token=AbC123"),
        )
        assertEquals("http://5.mdtv.me:80 /•/•/•.m3u8", StalkerUrls.shape("http://5.mdtv.me/john/secret99/12345.m3u8"))
        assertEquals("ffrt3 · (no link)", StalkerUrls.shape("ffrt3 something"))
    }

    @Test
    fun aPortalAddressGivesTheEndpointsToTry() {
        assertEquals(listOf("http://p.tv:8080/portal.php", "http://p.tv:8080/server/load.php"), StalkerUrls.endpoints("http://p.tv:8080/c/"))
        assertEquals(listOf("http://p.tv/stalker_portal/server/load.php"), StalkerUrls.endpoints("http://p.tv/stalker_portal/c"))
        assertEquals(listOf("http://p.tv/portal.php"), StalkerUrls.endpoints("http://p.tv/portal.php"))
        assertEquals(
            "no scheme, no path",
            listOf("http://p.tv/portal.php", "http://p.tv/server/load.php", "http://p.tv/stalker_portal/server/load.php"),
            StalkerUrls.endpoints(" p.tv/ "),
        )
        assertEquals(emptyList<String>(), StalkerUrls.endpoints("  "))
    }

    @Test
    fun macAddressesAreReadInAnyCommonWriting() {
        assertEquals("00:1A:79:AB:CD:EF", StalkerUrls.mac("00:1a:79:ab:cd:ef"))
        assertEquals("00:1A:79:AB:CD:EF", StalkerUrls.mac("00-1A-79-AB-CD-EF"))
        assertEquals("00:1A:79:AB:CD:EF", StalkerUrls.mac(" 001A79ABCDEF "))
        assertNull("too short", StalkerUrls.mac("00:1A:79:AB:CD"))
        assertNull("not hex", StalkerUrls.mac("00:1A:79:AB:CD:EG"))
    }

    @Test
    fun aCommandsAddressIsItsStreamLink() {
        assertEquals("http://p.tv/play/live.php?mac=x&stream=1&extension=ts", StalkerUrls.streamUrl("ffmpeg http://p.tv/play/live.php?mac=x&stream=1&extension=ts"))
        assertEquals("http://p.tv/ch/1", StalkerUrls.streamUrl("ffrt  http://p.tv/ch/1"))
        assertEquals("http://p.tv/ch/1", StalkerUrls.streamUrl("http://p.tv/ch/1"))
        assertNull(StalkerUrls.streamUrl("ffmpeg"))
    }

    @Test
    fun theHandshakeGivesAToken() {
        assertEquals("ABC123", StalkerJson.token(src("""{"js":{"token":"ABC123","random":"x"}}""")))
        assertNull(StalkerJson.token(src("""{"js":[]}""")))
        assertNull("a web page, not the portal", StalkerJson.token(src("<html>Not found</html>")))
    }

    /** Reddit (kaczi99): the portal's own account page says when the subscription ends, often in "phone". */
    @Test
    fun theAccountPageGivesTheLastDay() {
        fun ms(date: String) = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").parse(date)!!.time
        assertEquals(ms("2027-03-05 18:30"), StalkerJson.expires(src("""{"js":{"mac":"00:1A","phone":"March 5, 2027, 6:30 pm"}}""")))
        assertEquals(ms("2027-01-02 00:00"), StalkerJson.expires(src("""{"js":{"phone":"555-01-02","end_date":"2027-01-02 00:00:00"}}""")))
        for (none in listOf("Unlimited", "", "0000-00-00 00:00:00", "+48 555 010 203")) {
            assertNull(none, StalkerJson.expires(src("""{"js":{"phone":"$none"}}""")))
        }
        assertNull(StalkerJson.expires(src("""{"js":false}""")))
    }

    @Test
    fun genresNameTheGroupsButAll() {
        assertEquals(
            mapOf("1" to "News", "2" to "Sports"),
            StalkerJson.genres(src("""{"js":[{"id":"*","title":"All"},{"id":"1","title":"News"},{"id":2,"title":"Sports"}]}""")),
        )
    }

    @Test
    fun channelsKeepTheirNumberCommandLogoGroupAndGuideId() {
        val list = StalkerJson.channels(
            src(
                """{"js":{"total_items":3,"max_page_items":3,"data":[
                {"id":"10","name":"BBC One HD","number":"101","cmd":"ffmpeg http://p.tv/ch/10","logo":"http://p.tv/logo/10.png","tv_genre_id":"1","xmltv_id":"bbc1.uk"},
                {"id":11,"name":"Sky News","number":102,"cmd":"ffrt http://localhost/ch/11","logo":"","tv_genre_id":1,"xmltv_id":""},
                {"id":"12","name":"","cmd":"ffmpeg http://p.tv/ch/12"}]}}""",
            ),
        )
        assertEquals("a channel with no name is left out", listOf("10", "11"), list.map { it.id })
        assertEquals(StalkerChannel("10", "BBC One HD", 101, "ffmpeg http://p.tv/ch/10", "http://p.tv/logo/10.png", "1", "bbc1.uk"), list[0])
        assertEquals(StalkerChannel("11", "Sky News", 102, "ffrt http://localhost/ch/11", null, "1", null), list[1])
    }

    @Test
    fun createLinkGivesThePlayableAddress() {
        assertEquals("http://p.tv/live/10.ts?play_token=abc", StalkerJson.link(src("""{"js":{"id":"10","cmd":"ffmpeg http://p.tv/live/10.ts?play_token=abc"}}""")))
        assertNull(StalkerJson.link(src("""{"js":{"error":"nothing_to_play"}}""")))
    }

    /** GitHub #108: a season's number from its name when the portal gives none; episode numbers as numbers or text. */
    @Test
    fun seasonsGiveTheirCommandAndEpisodes() {
        val seasons = StalkerJson.seasons(src("""{"js":{"data":[{"name":"Сезон 3","cmd":"c3","series":["1","2"]},{"name":"Specials","cmd":"c0","series":[5]}]}}"""))
        assertEquals(listOf(StalkerSeason(3, "Сезон 3", "c3", listOf(1, 2)), StalkerSeason(2, "Specials", "c0", listOf(5))), seasons)
    }

    /** GitHub #111: an archive's length is in hours on Ministra portals and in days on the ones that copy its API. */
    @Test
    fun archiveLengthsInHoursOrDays() {
        assertEquals(7, StalkerJson.archiveDays(168))
        assertEquals(3, StalkerJson.archiveDays(3))
        assertEquals("none given: a week", 7, StalkerJson.archiveDays(null))
        val ch = StalkerJson.channels(src("""{"js":{"data":[{"id":"1","name":"A","cmd":"c","tv_archive":1,"tv_archive_duration":"72"},{"id":"2","name":"B","cmd":"c","tv_archive":"0"}]}}"""))
        assertEquals(listOf(3, null), ch.map { it.archiveDays })
    }

    @Test
    fun brokenAnswersGiveNothing() {
        assertEquals(emptyList<StalkerChannel>(), StalkerJson.channels(src("""{"js":"Authorization failed."}""")))
        assertEquals(emptyMap<String, String>(), StalkerJson.genres(src("garbage")))
    }

    @Test
    fun theTempLinkFlagAndCreateLinksPlainAnswerAreRead() {
        val page = StalkerJson.channels(okio.Buffer().writeUtf8("""{"js":{"total_items":2,"max_page_items":2,"data":[
            {"id":"1","name":"A","number":"1","cmd":"ffmpeg http://h/u/p/1","use_http_tmp_link":"0","use_load_balancing":0},
            {"id":"2","name":"B","number":"2","cmd":"ffrt http://localhost/ch/2_","use_http_tmp_link":"1"}]}}"""))
        assertEquals(listOf(false, true), page.map { it.tempLink })
        assertEquals("http://h/x.ts", StalkerJson.link(okio.Buffer().writeUtf8("""{"js":"ffmpeg http://h/x.ts"}""")))
        assertEquals("http://h/y.ts", StalkerJson.link(okio.Buffer().writeUtf8("""{"js":{"cmd":"auto http://h/y.ts"}}""")))
    }
}

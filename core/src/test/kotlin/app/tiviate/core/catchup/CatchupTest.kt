package app.tiviate.core.catchup

import app.tiviate.core.m3u.M3uEntry
import app.tiviate.core.m3u.M3uParser
import java.time.Instant
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchupTest {
    private val start = Instant.parse("2026-11-20T09:00:00Z").toEpochMilli() // 1795165200
    private val end = start + 30 * 60_000
    private val now = start + 2 * 3_600_000
    private val s = start / 1000
    private val e = end / 1000
    private val n = now / 1000

    private fun best(type: String?, source: String?, live: String, start: Long, end: Long, now: Long, zone: java.util.TimeZone = Catchup.UTC) =
        Catchup.urls(type, source, live, start, end, now, zone).firstOrNull()

    /** GitHub issue #7: days of archive without a type: playseek (cn: Huawei/ZTE first), Xtream, Flussonic or "shift", from the look of the link. */
    @Test
    fun anArchiveWithoutATypeFollowsTheLink() {
        val start = 1_792_756_800_000L
        val end = start + 3_600_000L
        val now = end + 600_000L
        val s = start / 1000
        val utc = Catchup.UTC
        // Xtream and Flussonic servers ignore a query they don't know and play live, so their own forms come first.
        val xt = Catchup.urls("auto", null, "http://h:8080/live/u/p/123.ts", start, end, now, local = utc)
        assertEquals("http://h:8080/timeshift/u/p/60/2026-10-23:12-00/123.ts", xt.first())
        val fs = Catchup.urls("auto", null, "http://h/ch/index.m3u8?q=1", start, end, now, local = utc)
        assertEquals("http://h/ch/archive-$s-3600.m3u8?q=1", fs.first())
        assertEquals("then the common form", "http://h/ch/index.m3u8?q=1&utc=$s&lutc=${now / 1000}", fs[fs.size - 2])
        assertEquals("playseek last", "http://h/ch/index.m3u8?q=1&playseek=20261023120000-20261023130000", fs.last())
        val plain = Catchup.urls("auto", null, "http://h/tv/5.m3u8", start, end, now, local = utc)
        assertEquals(listOf("http://h/tv/5.m3u8?utc=$s&lutc=${now / 1000}", "http://h/tv/5.m3u8?playseek=20261023120000-20261023130000"), plain)
        // PR #36 (yuxi1989): Huawei/ZTE links (/PLTV/, /TVOD/, GitHub #21) take playseek, in the server's clock, first; the query (often a token) stays.
        val hw = Catchup.urls("auto", null, "http://cdn/PLTV/88888888/224/3221227262/index.m3u8?token=t", start, end, now, local = java.util.TimeZone.getTimeZone("GMT+08:00"))
        assertEquals("http://cdn/PLTV/88888888/224/3221227262/index.m3u8?token=t&playseek=20261023200000-20261023210000", hw.first())
        // Many Huawei servers keep the archive under /TVOD/: that form comes next.
        assertEquals("http://cdn/TVOD/88888888/224/3221227262/index.m3u8?token=t&playseek=20261023200000-20261023210000", hw[1])
        assertEquals("a /TVOD/ link has no second form", 1, Catchup.urls("auto", null, "http://cdn/TVOD/1/index.m3u8", start, end, now).count { "/TVOD/" in it && "playseek=" in it })
        assertTrue(Catchup.available("auto", null, 3, start, end, now))
    }

    /**
     * GitHub #47: EDEM links (/iptv/<token>/<id>/index.m3u8, tvg-rec only) answer any file name in that folder with the
     * live stream, so a Flussonic name tried first "opened" and played live. Their own ?utc= form leads.
     */
    @Test
    fun edemLinksTryTheirUtcFormFirst() {
        val live = "http://xx.kazaktelekom.com/iptv/ABCD1234/106/index.m3u8"
        val links = Catchup.urls("auto", null, live, start, end, now)
        assertEquals("$live?utc=$s&lutc=$n", links.first())
        assertTrue("the other forms still follow", links.any { it.endsWith("/archive-$s-1800.m3u8") })
        assertEquals("a Flussonic stream named iptv keeps its own form first", "http://fs/iptv/ch/archive-$s-1800.m3u8", Catchup.urls("auto", null, "http://fs/iptv/ch/index.m3u8", start, end, now).first())
    }

    @Test
    fun xtreamUsesTheServersLocalTime() {
        assertEquals(
            "http://host:8080/timeshift/user/p%40ss/30/2026-11-20:10-00/123.ts",
            best("xc", null, "http://host:8080/live/user/p%40ss/123.m3u8", start, end, now, java.util.TimeZone.getTimeZone("Europe/Amsterdam")),
        )
        // Links without /live/ work too.
        assertEquals("http://host/timeshift/u/p/30/2026-11-20:09-00/7.ts", best("xc", null, "http://host/u/p/7", start, end, now))
        assertNull(best("xc", null, "http://host/playlist.m3u8", start, end, now))
        // Then the same as HLS and the older timeshift.php form, which some panels answer instead.
        assertEquals(
            listOf(
                "http://host/timeshift/u/p/30/2026-11-20:09-00/7.ts",
                "http://host/timeshift/u/p/30/2026-11-20:09-00/7.m3u8",
                "http://host/streaming/timeshift.php?username=u&password=p&stream=7&start=2026-11-20:09-00&duration=30",
            ),
            Catchup.urls("xc", null, "http://host/live/u/p/7.ts", start, end, now),
        )
    }

    /** GitHub #103 (Wink): "append" on a link that already has a query (a token) goes on with "&", not a second "?". */
    @Test
    fun appendOnALinkWithATokenJoinsTheQuery() {
        assertEquals(
            "https://cdn.example/CH/manifest.mpd?token=AB&offset=-7200&utcstart=$n",
            best("append", "?offset=-\${offset}&utcstart=\${timestamp}", "https://cdn.example/CH/manifest.mpd?token=AB", start, end, now),
        )
    }

    /** Report #232 (DuneHD): "&offset=…" on a link without a query starts it with "?"; one with a query keeps "&". */
    @Test
    fun appendStartingWithAmpersandOnALinkWithoutAQuery() {
        assertEquals(
            "https://cdn.example/CH/manifest.mpd?offset=-7200&utcstart=$n",
            best("append", "&offset=-\${offset}&utcstart=\${timestamp}", "https://cdn.example/CH/manifest.mpd", start, end, now),
        )
        assertEquals(
            "https://cdn.example/CH/manifest.mpd?token=AB&offset=-7200&utcstart=$n",
            best("append", "&offset=-\${offset}&utcstart=\${timestamp}", "https://cdn.example/CH/manifest.mpd?token=AB", start, end, now),
        )
    }

    @Test
    fun defaultAndAppendFillTheTemplate() {
        assertEquals(
            "http://arc.example/ch1?start=$s&end=$e&dur=1800&min=30&now=$n",
            best("default", "http://arc.example/ch1?start={utc}&end={utcend}&dur={duration}&min={duration:60}&now={lutc}", "http://live/ch1", start, end, now),
        )
        assertEquals(
            "http://live/ch1.m3u8?utc=$s&lutc=$n",
            best("append", "?utc=\${start}&lutc=\${timestamp}", "http://live/ch1.m3u8", start, end, now),
        )
        assertEquals(
            "http://arc/2026/11/20/09-00-00/x?o=2",
            best(null, "http://arc/{Y}/{m}/{d}/{H}-{M}-{S}/x?o={offset:3600}", "http://live", start, end, now),
        )
        assertEquals("http://arc/2026-11-20 09:00/x", best("default", "http://arc/{utc:Y-m-d H:M}/x", "http://live", start, end, now))
    }

    @Test
    fun shiftAndFlussonic() {
        assertEquals("http://live/ch?token=a&utc=$s&lutc=$n", best("shift", null, "http://live/ch?token=a", start, end, now))
        assertEquals("http://fs/ch1/archive-$s-1800.m3u8?token=a", best("flussonic", null, "http://fs/ch1/index.m3u8?token=a", start, end, now))
        assertEquals("http://fs/ch1/timeshift_abs-$s.ts", best("fs", null, "http://fs/ch1/mpegts", start, end, now))
    }

    /** GitHub #31: "shift" with a whole archive link (another host) uses that link; the live link's own "shift" form comes next. */
    @Test
    fun shiftWithAWholeArchiveLinkUsesIt() {
        val source = "http://arc.example/antik_archive.php?channel=ns1&utc={utc}&duration={duration}"
        assertEquals(
            listOf("http://arc.example/antik_archive.php?channel=ns1&utc=$s&duration=1800", "http://live/ns1/playlist.m3u8?utc=$s&lutc=$n"),
            Catchup.urls("shift", source, "http://live/ns1/playlist.m3u8", start, end, now),
        )
        // A relative source keeps "shift" as it was: the live link's form only.
        assertEquals(listOf("http://live/ch?utc=$s&lutc=$n"), Catchup.urls("shift", "?utc={utc}", "http://live/ch", start, end, now))
    }

    /** GitHub issue #4: this exact line showed no archive. */
    @Test
    fun theFlussonicLineOfIssue4HasAnArchiveWhateverItsLinkLooksLike() {
        for (link in listOf("http://fs.example:8080/xxxx/index.m3u8?token=a", "http://fs.example/xxxx/mpegts", "http://fs.example/xxxx/live?token=a", "http://fs.example/xxxx", "http://fs.example/xxxx/")) {
            val entries = ArrayList<M3uEntry>()
            M3uParser.parse(Buffer().writeUtf8("#EXTM3U\n#EXTINF:0  catchup=\"flussonic\" catchup-days=\"3\",XXXX\n$link\n")) { entries += it }
            val e = entries.single()
            assertEquals("flussonic" to 3, e.catchup to e.catchupDays)
            assertTrue(link, Catchup.available(e.catchup, e.catchupSource, e.catchupDays, start, end, now))
            assertTrue("no archive link for $link", Catchup.urls(e.catchup, e.catchupSource, e.url, start, end, now).isNotEmpty())
        }
    }

    @Test
    fun flussonicOffersEveryLinkFormItsServersUseBestFirst() {
        fun urls(live: String, type: String = "flussonic") = Catchup.urls(type, null, live, start, end, now)
        assertEquals(
            listOf("archive-$s-1800.m3u8", "index-$s-1800.m3u8", "timeshift_abs-$s.m3u8", "timeshift_rel-7200.m3u8").map { "http://fs/ch/$it?t=1" },
            urls("http://fs/ch/index.m3u8?t=1"),
        )
        // One-track links keep their track.
        assertEquals(listOf("mono-$s-1800.m3u8", "archive-$s-1800.m3u8", "mono-timeshift_rel-7200.m3u8").map { "http://fs/ch/$it" }, urls("http://fs/ch/mono.m3u8"))
        assertEquals(listOf("timeshift_abs-$s.ts", "archive-$s-1800.ts", "archive-$s-1800.m3u8").map { "http://fs/ch/$it" }, urls("http://fs/ch/mpegts"))
        // No known file name: the last part is the output name, or the stream itself.
        assertEquals("http://fs/ch/archive-$s-1800.m3u8?t=1", urls("http://fs/ch/live?t=1").first())
        assertTrue("http://fs/ch/live/archive-$s-1800.m3u8?t=1" in urls("http://fs/ch/live?t=1"))
        assertEquals("http://fs/ch/archive-$s-1800.m3u8", urls("http://fs/ch").first())
        assertEquals("MPEG-TS asked for", "http://fs/ch/timeshift_abs-$s.ts", urls("http://fs/ch/live", "flussonic-ts").first())
    }

    @Test
    fun onlyPastProgrammesInsideTheArchiveWindow() {
        assertTrue(Catchup.available("xc", null, 3, start, end, now))
        assertFalse("still on air", Catchup.available("xc", null, 3, start, now + 60_000, now))
        assertFalse("older than the archive", Catchup.available("xc", null, 1, start - 2 * 86_400_000L, end - 2 * 86_400_000L, now))
        assertTrue("no days given: a week", Catchup.available("default", "http://a/{utc}", null, start - 6 * 86_400_000L, end - 6 * 86_400_000L, now))
        assertFalse("no catch-up", Catchup.available(null, null, 7, start, end, now))
        assertFalse("type without a template", Catchup.available("default", " ", 7, start, end, now))
    }

    /** Discussion #184 (drnks1-rgb): the programme on air plays from its start, its links ending "now"; ended ones keep theirs. */
    @Test
    fun theProgrammeOnAirPlaysFromItsStartUpToNow() {
        val onAirEnd = start + 90 * 60_000 // on air until 10:30
        val now = start + 20 * 60_000 + 30_000 // 09:20:30
        val n = now / 1000
        assertTrue(Catchup.fromStart("xc", null, 3, start, onAirEnd, now))
        assertTrue("a guessed archive too", Catchup.fromStart(Catchup.effectiveType(null, null, guess = true), null, null, start, onAirEnd, now))
        assertFalse("began under a minute ago", Catchup.fromStart("xc", null, 3, now - 30_000, onAirEnd, now))
        assertFalse("not on air any more", Catchup.fromStart("xc", null, 3, start, end, start + 2 * 3_600_000))
        assertFalse("no archive", Catchup.fromStart(null, null, 3, start, onAirEnd, now))
        assertFalse("began before the archive reaches (a weeks-long entry)", Catchup.fromStart("xc", null, 1, start - 2 * 86_400_000L, onAirEnd, now))
        assertFalse("aired programmes stay with available()", Catchup.available("xc", null, 3, start, onAirEnd, now))
        // Xtream: 21 minutes (to 09:20:30, rounded up), not the programme's 90.
        assertEquals("http://host/timeshift/u/p/21/2026-11-20:09-00/7.ts", Catchup.urls("xc", null, "http://host/live/u/p/7.ts", start, onAirEnd, now).first())
        assertEquals("http://fs/ch/archive-$s-1230.m3u8", Catchup.urls("flussonic", null, "http://fs/ch/index.m3u8", start, onAirEnd, now).first())
        assertEquals("http://a/ch?s=$s&e=$n&d=1230", Catchup.urls("default", "http://a/ch?s={utc}&e={utcend}&d={duration}", "http://live", start, onAirEnd, now).single())
        assertEquals("http://live/ch?utc=$s&lutc=$n", Catchup.urls("shift", null, "http://live/ch", start, onAirEnd, now).single())
    }

    /** GitHub issue #21: TiviMate's ${(b)…}/${(e)…} templates and {local:…}, in the box's own time; the UTC forms stay UTC. */
    @Test
    fun localTimeTemplatesUseTheDevicesClock() {
        val china = java.util.TimeZone.getTimeZone("Asia/Shanghai") // 09:00Z is 17:00 there
        val tivimate = "http://cdn/TVOD/1.m3u8?playseek=\${(b)yyyyMMddHHmmss}-\${(e)yyyyMMddHHmmss}"
        assertEquals("http://cdn/TVOD/1.m3u8?playseek=20261120170000-20261120173000",
            Catchup.urls("default", tivimate, "http://cdn/PLTV/1.m3u8", start, end, now, local = china).single())
        assertEquals("http://cdn/a?b=2026-11-20T17:00&e=1730&n=1900",
            Catchup.urls("default", "http://cdn/a?b={local:Y-m-dTH:M}&e={localend:HM}&n={localnow:HM}", "http://cdn/live", start, end, now, local = china).single())
        assertEquals("the UTC forms are unchanged", "http://cdn/a?s=20261120090000&u=$s",
            Catchup.urls("default", "http://cdn/a?s={utc:YmdHMS}&u={utc}", "http://cdn/live", start, end, now, local = china).single())
        assertEquals("a pattern that isn't one is left as written", "http://cdn/a?x=\${(b)not-a-pattern-q}",
            Catchup.urls("default", "http://cdn/a?x=\${(b)not-a-pattern-q}", "http://cdn/live", start, end, now, local = china).single())
    }
}

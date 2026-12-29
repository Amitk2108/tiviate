package app.tiviate.data.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** Report 448: guide links written relative to the playlist, or without http://, failed at every guide update. */
class GuideLinksTest {
    private val playlist = "http://panel.example:8080/get.php?username=u&password=p&type=m3u_plus"

    @Test
    fun relativeLinksAreReadAgainstThePlaylist() {
        assertEquals("http://panel.example:8080/xmltv.php?username=u", GuideLinks.resolve("xmltv.php?username=u", playlist))
        assertEquals("http://panel.example:8080/epg.xml.gz", GuideLinks.resolve("epg.xml.gz", playlist))
        assertEquals("http://panel.example:8080/guides/epg.xml", GuideLinks.resolve("/guides/epg.xml", playlist))
    }

    @Test
    fun aBareHostGetsHttp() {
        assertEquals("http://epgshare01.online/epgshare01/epg_ripper_ALL.xml.gz", GuideLinks.resolve("epgshare01.online/epgshare01/epg_ripper_ALL.xml.gz", playlist))
        assertEquals("http://epg.example.com:8000/guide.xml", GuideLinks.resolve("epg.example.com:8000/guide.xml", null))
    }

    @Test
    fun fullLinksAndThePortalsGuideStayAndEachOfAListIsRead() {
        assertEquals("https://a.example/g.xml", GuideLinks.resolve("https://a.example/g.xml", playlist))
        assertEquals("stalker-guide:12", GuideLinks.resolve("stalker-guide:12", playlist))
        assertEquals("https://a.example/g.xml,http://panel.example:8080/epg.xml", GuideLinks.resolve("https://a.example/g.xml, epg.xml", playlist))
        assertEquals("a file's relative link stays (no address to read it against)", "epg.xml", GuideLinks.resolve("epg.xml", null))
    }
}

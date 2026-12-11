package app.tiviate.core.xtream

import org.junit.Assert.assertEquals
import org.junit.Test

/** A provider's backup addresses: when one server is down, the same link on another. */
class XtreamServersTest {

    @Test
    fun backupAddressesAreReadLikeTheServerField() {
        assertEquals(
            listOf("http://b.tv:8080", "https://c.tv", "http://d.tv"),
            XtreamServers.parse(" b.tv:8080, https://c.tv/  \n d.tv/player_api.php?x=1 , b.tv:8080 "),
        )
        assertEquals(emptyList<String>(), XtreamServers.parse(null))
    }

    @Test
    fun aLinkMovesToEachBackupKeepingItsPath() {
        val link = "http://a.tv:80/live/u/p/42.ts"
        assertEquals(
            listOf("http://b.tv:8080/live/u/p/42.ts", "https://c.tv/live/u/p/42.ts"),
            XtreamServers.onBackups(link, "a.tv:80", listOf("http://b.tv:8080", "https://c.tv", "http://a.tv:80")),
        )
        assertEquals("another server's link isn't moved", emptyList<String>(), XtreamServers.onBackups("http://x.tv/live/u/p/1.ts", "a.tv:80", listOf("http://b.tv")))
    }
}

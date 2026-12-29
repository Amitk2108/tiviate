package app.tiviate.core.m3u

import org.junit.Assert.assertEquals
import org.junit.Test

/** GitHub #220: Dropbox share links give the file, not Dropbox's page. */
class ShareLinksTest {
    @Test
    fun dropboxShareLinksAskForTheFile() {
        assertEquals("https://www.dropbox.com/scl/fi/abc/list.m3u8?rlkey=x&dl=1", ShareLinks.direct("https://www.dropbox.com/scl/fi/abc/list.m3u8?rlkey=x&dl=0"))
        assertEquals("https://www.dropbox.com/s/abc/list.m3u?dl=1", ShareLinks.direct("https://www.dropbox.com/s/abc/list.m3u"))
        assertEquals("https://dropbox.com/s/abc/list.m3u?raw=1", ShareLinks.direct("https://dropbox.com/s/abc/list.m3u?raw=1"))
        assertEquals("http://example.com/get.php?dl=0", ShareLinks.direct("http://example.com/get.php?dl=0"))
    }
}

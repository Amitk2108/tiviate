package app.tiviate.core.catchup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchupSealTest {

    @Test
    fun aLiveLookingPlaylistGetsItsEndTag() {
        val list = "#EXTM3U\r\n#EXT-X-TARGETDURATION:10\r\n#EXTINF:10,\r\nlive1.ts\r\n"
        assertTrue(CatchupSeal.isSealable(list))
        val sealed = CatchupSeal.seal(list)
        assertTrue(sealed.contains("#EXT-X-ENDLIST"))
        assertTrue(sealed.startsWith("#EXTM3U"))
        assertTrue(sealed.endsWith("#EXT-X-ENDLIST\n"))
    }

    @Test
    fun anAlreadyFinishedPlaylistIsUntouched() {
        val list = "#EXTM3U\n#EXTINF:10,\ns1.ts\n#EXT-X-ENDLIST\n"
        assertFalse(CatchupSeal.isSealable(list))
        assertEquals(list, CatchupSeal.seal(list))
    }

    @Test
    fun anythingThatIsNoPlaylistIsUntouched() {
        assertEquals("<html>error</html>", CatchupSeal.seal("<html>error</html>"))
        assertEquals("", CatchupSeal.seal(""))
    }
}

package app.tiviate.data.stalker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Some Stalker portals work, some don't" (Reddit, report 305): which link a portal channel plays first, and the swap. */
@RunWith(RobolectricTestRunner::class)
class StalkerOwnLinkTest {
    private fun live(playlist: Long, cmd: String, temp: Boolean?) = StalkerLinks.link(StalkerLinks.of(playlist, cmd, "1", temp))!!

    @Test
    fun aChannelPlaysItsOwnLinkUnlessThePortalAsksForCreateLink() {
        assertTrue("use_http_tmp_link 0: as a MAG box, its own link", StalkerLinks.prefersOwn(live(801, "ffmpeg http://h.example/u/p/1", temp = false)))
        assertFalse("use_http_tmp_link 1: create_link's", StalkerLinks.prefersOwn(live(801, "ffmpeg http://h.example/u/p/2", temp = true)))
        assertFalse("the portal didn't say: create_link's, as before", StalkerLinks.prefersOwn(live(801, "ffmpeg http://h.example/u/p/3", temp = null)))
        assertFalse("a placeholder has no own link", StalkerLinks.prefersOwn(live(801, "ffrt http://localhost/ch/4_", temp = false)))
        assertNull(StalkerLinks.ownLink("ffrt3 http://127.0.0.1:80/ch/5_"))
        assertEquals("http://h.example/u/p/6", StalkerLinks.ownLink("ffmpeg http://h.example/u/p/6"))
    }

    @Test
    fun theOtherLinkIsTriedOnceAndThePortalLearnsIt() {
        val first = live(901, "ffmpeg http://h.example:80/u/p/3521", temp = null)
        val link = StalkerLinks.of(901, first.cmd, "1", null)
        assertTrue("create_link's refused: its own next", StalkerLinks.failed(link))
        assertTrue(StalkerLinks.prefersOwn(first))
        StalkerLinks.played(link)
        // Another channel of the same portal starts with its own link.
        val second = live(901, "ffmpeg http://h.example:80/u/p/3522", temp = null)
        assertTrue(StalkerLinks.prefersOwn(second))
        // Its own link failing too: back to create_link's, and no more swinging.
        assertFalse(StalkerLinks.failed(StalkerLinks.of(901, second.cmd, "1", null)))
        assertFalse(StalkerLinks.prefersOwn(second))
    }

    @Test
    fun anOwnLinkTheServerRefusesGivesWayToCreateLink() {
        val ch = live(903, "ffmpeg http://h.example/u/p/77?play_token=old", temp = false)
        assertTrue(StalkerLinks.prefersOwn(ch))
        assertTrue(StalkerLinks.failed(StalkerLinks.of(903, ch.cmd, "1", false)))
        assertFalse(StalkerLinks.prefersOwn(ch))
    }

    @Test
    fun aPlaceholderCommandHasNothingToSwapTo() {
        assertFalse(StalkerLinks.failed(StalkerLinks.of(902, "ffrt http://localhost/ch/12_", "1", null)))
        assertFalse(StalkerLinks.failed("http://not.a.portal/link"))
    }
}

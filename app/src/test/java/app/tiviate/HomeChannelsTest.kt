package app.tiviate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeChannelsTest {

    @Test
    fun aLinkLeadsBackToItsChannel() {
        val key = "tvg:bbc.one&uk=1 / HD"
        assertEquals(7L to key, HomeChannels.parse(HomeChannels.link(7, key)))
    }

    @Test
    fun otherLinksAreIgnored() {
        assertNull(HomeChannels.parse("tiviate://play")) // the row's own link just opens the app
        assertNull(HomeChannels.parse("tiviate://play?p=x&k=a"))
        assertNull(HomeChannels.parse("tiviate://play?p=3&k="))
        assertNull(HomeChannels.parse("https://play?p=3&k=a"))
        assertNull(HomeChannels.parse("not a link %%"))
        assertNull(HomeChannels.parse(null))
    }

    /** imd-tv idea (0.7.4): a Watch Next entry opens its film's or series' page; a channel link never reads as one. */
    @Test
    fun watchNextLinksGoBackToTheirTitle() {
        val link = HomeChannels.titleLink(3, "episode:77")
        org.junit.Assert.assertEquals(3L to "episode:77", HomeChannels.parseTitle(link))
        org.junit.Assert.assertNull(HomeChannels.parse(link))
        org.junit.Assert.assertNull(HomeChannels.parseTitle(HomeChannels.link(3, "Sport One")))
    }
}

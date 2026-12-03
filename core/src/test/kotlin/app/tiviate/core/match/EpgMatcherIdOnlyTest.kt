package app.tiviate.core.match

import app.tiviate.core.xmltv.XmltvChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** GitHub discussion #19: "Match guides by channel id only" (Settings, off by default) never matches by name. */
class EpgMatcherIdOnlyTest {
    private fun matcher(idOnly: Boolean) = EpgMatcher(idOnly = idOnly).apply {
        add(1, 0, XmltvChannel("bbc1.uk", listOf("BBC One"), null))
        add(1, 0, XmltvChannel("my.own", listOf("Sport Two"), null))
    }

    @Test
    fun theChannelIdStillMatches() {
        assertEquals("my.own", matcher(true).match("MY.OWN", listOf("A Long Name Of My Own Choosing"))?.xmltvId)
    }

    @Test
    fun aNameNeverMatches() {
        assertNull("an id the guide doesn't have", matcher(true).match("other.id", listOf("BBC One")))
        assertNull("no id at all", matcher(true).match(null, listOf("Sport Two")))
        assertEquals("off: names match as before", "bbc1.uk", matcher(false).match("other.id", listOf("BBC One"))?.xmltvId)
    }
}

package app.tiviate.core.match

import app.tiviate.core.xmltv.XmltvChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** imd-tv idea (0.7.4): "Match guides more loosely" (Settings, off by default). */
class EpgMatcherLooseTest {
    private fun matcher(loose: Boolean, vararg names: String) = EpgMatcher(loose).apply {
        names.forEachIndexed { i, n -> add(1, 0, XmltvChannel("g$i", listOf(n), null)) }
    }

    @Test
    fun anAmpersandIsAnAnd() {
        assertEquals("g0", matcher(true, "Rock and Roll TV").match(null, listOf("Rock & Roll TV"))?.xmltvId)
        assertEquals("g0", matcher(true, "Rock & Roll TV").match(null, listOf("Rock and Roll TV"))?.xmltvId)
        assertNull("only when turned on", matcher(false, "Rock and Roll TV").match(null, listOf("Rock & Roll TV")))
    }

    @Test
    fun aLongNameOneLetterApartMatchesWhenItIsTheOnlyOne() {
        assertEquals("g0", matcher(true, "Sky Cinema Premiere").match(null, listOf("Sky Cinema Premier"))?.xmltvId)
        assertNull("short names can't", matcher(true, "Kino").match(null, listOf("Kina")))
        assertNull("never another number", matcher(true, "Canal Sport 2").match(null, listOf("Canal Sport 3")))
        assertNull("two close ones: no guess", matcher(true, "Movies Channel A", "Movies Channel B").match(null, listOf("Movies Channel C")))
        assertNull("only when turned on", matcher(false, "Sky Cinema Premiere").match(null, listOf("Sky Cinema Premier")))
    }

    /** Report 648: names are found by their halves now, so one letter changed, added or left out must be found at every place. */
    @Test
    fun oneLetterIsFoundWhereverItIs() {
        for (name in listOf("abcdefgh", "abcdefghi", "discoverychannelhistoria")) {
            val m = matcher(true, name)
            for (i in name.indices) {
                assertEquals("changed at $i", "g0", m.match(null, listOf(name.replaceRange(i, i + 1, "x")))?.xmltvId)
                assertEquals("added at $i", "g0", m.match(null, listOf(name.substring(0, i) + "x" + name.substring(i)))?.xmltvId)
                if (name.length > 8) assertEquals("left out at $i", "g0", m.match(null, listOf(name.removeRange(i, i + 1)))?.xmltvId)
            }
            assertNull("two letters are too many", m.match(null, listOf("xx" + name.drop(2))))
        }
    }

    @Test
    fun anExactNameStillWinsOverACloseOne() {
        assertEquals("g1", matcher(true, "Sky Cinema Premiere", "Sky Cinema Premier").match(null, listOf("Sky Cinema Premier"))?.xmltvId)
    }
}

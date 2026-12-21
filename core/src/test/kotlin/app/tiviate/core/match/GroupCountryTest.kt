package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** imd-tv idea (0.7.4): Choose countries reads the country a group's name starts with. */
class GroupCountryTest {

    @Test
    fun theUsualWaysOfWritingIt() {
        assertEquals("UK", GroupCountry.of("UK | SPORTS"))
        assertEquals("UK", GroupCountry.of("uk: News"))
        assertEquals("DE", GroupCountry.of("|DE| Nachrichten"))
        assertEquals("FR", GroupCountry.of("[FR] Cinéma"))
        assertEquals("USA", GroupCountry.of("USA - Movies"))
        assertEquals("PL", GroupCountry.of("(PL) Sport"))
    }

    /** Norway's groups and styled letters were left out, so they stayed whatever countries were chosen. */
    @Test
    fun norwayAndStyledLetters() {
        assertEquals("NO", GroupCountry.of("NO| NORWAY ᵛᴵᴾ"))
        assertEquals("NO", GroupCountry.of("NO: NRK1"))
        assertEquals("NO", GroupCountry.of("ᴺᴼ| ULTRA RAW DOLBY AUDIO"))
        assertEquals("UK", GroupCountry.of("ＵＫ | News"))
        assertEquals("EN", GroupCountry.of("EN - NEW RELEASE"))
    }

    @Test
    fun groupsWithoutOneStayOut() {
        assertNull(GroupCountry.of("Sports"))
        assertNull(GroupCountry.of("4K Movies"))
        assertNull(GroupCountry.of("VIP | Events"))
        assertNull(GroupCountry.of("HD"))
    }
}

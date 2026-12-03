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

    @Test
    fun groupsWithoutOneStayOut() {
        assertNull(GroupCountry.of("Sports"))
        assertNull(GroupCountry.of("4K Movies"))
        assertNull(GroupCountry.of("VIP | Events"))
        assertNull(GroupCountry.of("HD"))
    }
}

package app.tiviate.core.sports

import app.tiviate.core.match.ChannelCountry
import app.tiviate.core.match.GameMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ESPN's broadcaster names found among playlist channels. */
class NetworksTest {

    @Test
    fun regionalNetworksMatchHowPlaylistsNameThem() {
        assertTrue(GameMatcher.network("MNMT", "US: Monumental Sports Network HD"))
        assertTrue("Bally's old name", GameMatcher.network("FDSNOH", "Bally Sports Ohio"))
        assertTrue(GameMatcher.network("FDSNOH", "US| FanDuel Sports Ohio FHD"))
        assertTrue("the feed's older short form", GameMatcher.network("BSDET", "FanDuel Sports Network Detroit"))
        assertTrue(GameMatcher.network("NBC Sports BA", "NBC Sports Bay Area"))
        assertTrue(GameMatcher.network("SNLA", "Spectrum SportsNet LA"))
        assertTrue(GameMatcher.network("MSGSN", "MSG Sportsnet"))
        assertTrue(GameMatcher.network("NESN", "NESN"))
        assertTrue(GameMatcher.network("MARQ", "Marquee Sports Network"))
        assertTrue(GameMatcher.network("YES", "YES Network"))
        assertFalse("another region", GameMatcher.network("FDSNOH", "FanDuel Sports Detroit"))
    }

    @Test
    fun nationalNetworksByTheirChannelNames() {
        assertTrue(GameMatcher.network("CBSSN", "CBS Sports Network"))
        assertTrue(GameMatcher.network("NFL Net", "NFL Network"))
        assertTrue(GameMatcher.network("ESPN2", "US: ESPN 2"))
        assertTrue(GameMatcher.network("FS1", "Fox Sports 1 HD"))
        assertTrue(GameMatcher.network("TNT", "TNT"))
        assertFalse("TNT Sports is Britain's", GameMatcher.network("TNT", "TNT Sports 1"))
        assertTrue(GameMatcher.network("TSN2", "CA: TSN 2"))
        assertTrue(GameMatcher.network("SN", "Sportsnet Ontario"))
        assertTrue(GameMatcher.network("MSG+", "MSG Plus"))
        assertTrue("a + network that is a channel", GameMatcher.networkTerms("NESN+").isNotEmpty())
        assertTrue("streaming apps stay out", GameMatcher.networkTerms("Mammoth+").isEmpty())
    }

    @Test
    fun aUsNetworkIsNotAnotherCountrysChannelOfTheSameName() {
        assertFalse(GameMatcher.network("USA Net", "CA: USA Network"))
        assertFalse(GameMatcher.network("USA Net", "USA Network (CA)"))
        assertFalse(GameMatcher.network("ESPN", "UK | ESPN"))
        assertTrue(GameMatcher.network("USA Net", "USA: USA Network"))
        assertTrue("untagged lists are mostly one country's", GameMatcher.network("USA Net", "USA Network"))
        assertFalse("by its group", GameMatcher.network("TNT", "TNT", group = "UK | ENTERTAINMENT"))
        assertTrue(GameMatcher.network("TNT", "TNT", group = "USA | ENTERTAINMENT"))
        assertFalse("Canada's networks too", GameMatcher.network("TSN1", "US: TSN 1"))
    }

    @Test
    fun westFeedsAreOnlyTheLastChoice() {
        assertTrue(Networks.westFeed("USA Net", "USA Network West"))
        assertTrue(Networks.westFeed("TNT", "US: TNT Pacific HD"))
        assertFalse(Networks.westFeed("USA Net", "USA Network East"))
        assertFalse("a region named West is its own network", Networks.westFeed("SNW", "Sportsnet West"))
        assertFalse("not a US network", Networks.westFeed("Sky Sports", "Sky Sports West"))
    }

    @Test
    fun aChannelsCountryFromItsTagOrGroup() {
        assertEquals("US", ChannelCountry.of("US | ESPN"))
        assertEquals("US", ChannelCountry.of("USA: ESPN"))
        assertEquals("GB", ChannelCountry.of("UK: Sky Sports Main Event"))
        assertEquals("CA", ChannelCountry.of("TSN 1 CA"))
        assertEquals("CA", ChannelCountry.of("TSN 1 (CA) FHD"))
        assertEquals("DE", ChannelCountry.of("Sky Sport 1", "DE | SPORT"))
        assertNull(ChannelCountry.of("ESPN HD"))
        assertNull("a channel's own letters", ChannelCountry.of("MSG"))
    }
}

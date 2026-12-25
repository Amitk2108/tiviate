package app.tiviate.core.sports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeaguesTest {

    @Test
    fun everyLeagueHasAUniqueIdAndAGroup() {
        val groups = setOf("Football", "US sports", "Cricket", "Motorsport", "Fighting", "Tennis", "Rugby", "Golf")
        assertEquals(Leagues.ALL.size, Leagues.ALL.map { it.id }.toSet().size)
        for (league in Leagues.ALL) {
            assertTrue(league.id, league.group in groups)
            assertTrue(league.id, league.name.isNotBlank() && league.words.isNotEmpty())
        }
        assertEquals("Premier League", Leagues.byId("soccer/eng.1")?.name)
        assertNull(Leagues.byId("soccer/nowhere.9"))
        assertTrue("football lists the home side first", Leagues.byId("soccer/eng.1")!!.homeFirst)
        assertFalse(Leagues.byId("football/nfl")!!.homeFirst)
        assertTrue("F1 has no teams", Leagues.byId("racing/f1")!!.event)
        assertEquals(300, Leagues.byId("mma/ufc")!!.lateMin)
        assertEquals("&groups=80", Leagues.byId("football/college-football")!!.query)
        assertEquals(Leagues.CRICKET_INTL, Leagues.byId(Leagues.CRICKET_INTL)?.id)
    }

    @Test
    fun theDefaultsFollowTheCountry() {
        val us = Leagues.defaults("US")
        assertTrue("football/nfl" in us)
        assertFalse("soccer/eng.2" in us)
        val gb = Leagues.defaults("GB")
        assertTrue("soccer/eng.2" in gb)
        assertFalse("football/nfl" in gb)
        assertEquals(
            setOf("soccer/eng.1", "soccer/uefa.champions", "racing/f1", "mma/ufc", "tennis/atp", "tennis/wta"),
            Leagues.defaults(""),
        )
        assertFalse("1.5 MB a day: on nowhere", "basketball/mens-college-basketball" in us)
    }

    /** 0.7.4 (Tevium idea): rugby and golf can be picked, and are on nowhere until then. */
    @Test
    fun rugbyAndGolfAreOnNowhereUntilPicked() {
        val added = Leagues.ALL.filter { it.id.startsWith("rugby") || it.id.startsWith("golf/") }
        assertTrue(added.map { it.id }.containsAll(listOf("rugby/180659", "rugby/267979", "rugby-league/3", "golf/pga", "golf/eur", "golf/lpga")))
        assertTrue(Leagues.byId("rugby/180659")!!.homeFirst)
        assertTrue(Leagues.byId("golf/pga")!!.event)
        for (country in listOf("", "GB", "IE", "FR", "AU", "NZ", "ZA", "US")) {
            assertTrue(country, added.none { it.id in Leagues.defaults(country) })
        }
    }

    @Test
    fun aGuideWordNeverNamesTwoSports() {
        val sports = Leagues.ALL.flatMap { l -> l.words.map { it to l.id.substringBefore('/') } }.groupBy({ it.first }, { it.second })
        val shared = sports.filterValues { it.toSet().size > 1 }
        assertTrue("\"ncaa\" was in both college leagues: $shared", shared.isEmpty())
        assertTrue("other series' grands prix", "motogp" in Leagues.byId("racing/f1")!!.notWords)
        assertTrue("the women's tour rules out the men's", "atp" in Leagues.byId("tennis/wta")!!.notWords)
        assertFalse("college names nest (\"Georgia\" in \"Georgia Tech\"): no guesses", Leagues.byId("football/college-football")!!.guesses)
        assertTrue(Leagues.byId("soccer/eng.1")!!.guesses)
    }

    @Test
    fun footballClubsAreFollowedAcrossCompetitions() {
        assertEquals("soccer", Leagues.family("soccer/eng.1"))
        assertEquals(Leagues.family("soccer/eng.1"), Leagues.family("soccer/uefa.champions"))
        assertEquals("football/nfl", Leagues.family("football/nfl"))
        assertNotEquals(Leagues.family("basketball/nba"), Leagues.family("basketball/mens-college-basketball"))
    }

    /** More leagues where ESPN has a scoreboard, on nowhere until picked. */
    @Test
    fun wnbaCflAndPwhlAreOnNowhereUntilPicked() {
        val added = listOf("basketball/wnba", "football/cfl", "hockey/pwhl").map { Leagues.byId(it)!! }
        for (country in listOf("", "US", "CA", "GB")) assertTrue(country, added.none { it.id in Leagues.defaults(country) })
        assertTrue(Leagues.byId("basketball/wnba")!!.women)
        assertFalse(Leagues.byId("basketball/nba")!!.women)
    }
}

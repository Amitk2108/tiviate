package app.tiviate.core.match

import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Leagues
import app.tiviate.core.sports.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameMatcherTest {

    private fun side(display: String, short: String = display, id: String? = null) = Side(id, display, short, listOf(display, short).distinct(), null, false)

    private fun game(league: String, home: Side?, away: Side?, title: String = "${away?.name} at ${home?.name}", networks: List<String> = emptyList()) =
        Game("1", league, 0L, null, false, GameState.PRE, null, title, home, away, networks)

    private fun seen(game: Game, title: String, subtitle: String? = null) = GameMatcher.programme(game, Leagues.byId(game.league)!!, title, subtitle)

    private val arsenalCity = game("soccer/eng.1", side("Arsenal", id = "359"), side("Manchester City", "Man City", "382"))
    private val saintsBengals = game("football/nfl", side("Cincinnati Bengals", "Bengals"), side("New Orleans Saints", "Saints"))
    private val race = game("racing/f1", null, null, title = "Etihad Airways Abu Dhabi Grand Prix · Race")
    private val fight = game("mma/ufc", side("Magomedov"), side("Adesanya"), title = "UFC Fight Night: Adesanya vs Magomedov")
    private val patriotsChargers = game("football/nfl", side("Los Angeles Chargers", "Chargers"), side("New England Patriots", "Patriots"), networks = listOf("CBS"))

    @Test
    fun bothTeamsInTheTitleOrSubtitleShowIt() {
        assertEquals(Seen.SURE, seen(arsenalCity, "Live Premier League: Arsenal v Man City"))
        assertEquals(Seen.SURE, seen(saintsBengals, "NFL Football", "Saints at Bengals"))
    }

    @Test
    fun oneTeamAndTheLeagueIsMaybe() {
        assertEquals(Seen.MAYBE, seen(arsenalCity, "Premier League Live: Arsenal"))
        assertNull("one team without the league", seen(arsenalCity, "Arsenal Fan TV"))
    }

    @Test
    fun accentsClubLettersAndCommonNamesMatch() {
        val atletico = game("soccer/uefa.champions", side("Atlético Madrid"), side("Viking FK"))
        assertEquals(Seen.SURE, seen(atletico, "Atletico Madrid v Viking"))
        val inter = game("soccer/uefa.champions", side("Internazionale"), side("Bayern Munich"))
        assertEquals(Seen.SURE, seen(inter, "Inter v Bayern München"))
        val bournemouth = game("soccer/eng.1", side("AFC Bournemouth"), side("Paris Saint-Germain"))
        assertEquals(Seen.SURE, seen(bournemouth, "Friendly: Bournemouth v PSG"))
    }

    @Test
    fun wholeWordsOnly() {
        val heatCavaliers = game("basketball/nba", side("Cleveland Cavaliers", "Cavaliers"), side("Miami Heat", "Heat"))
        assertNull(seen(heatCavaliers, "Heathrow: Britain's Busiest Airport"))
    }

    @Test
    fun replaysAndOtherGamesDontMatch() {
        assertNull(seen(arsenalCity, "Arsenal v Man City - Highlights"))
        assertEquals("live is never a replay", Seen.SURE, seen(arsenalCity, "Match of the Day Live", "Arsenal v Man City"))
        assertNull("the women's game", seen(arsenalCity, "Arsenal Women v Manchester City Women"))
        assertNull("under-21s", seen(arsenalCity, "Premier League 2: Arsenal U21 v Man City U21"))
        val georgiaKentucky = game("football/college-football", side("Kentucky Wildcats", "Kentucky"), side("Georgia Bulldogs", "Georgia"))
        assertNull("another sport, same schools", seen(georgiaKentucky, "NCAA Basketball: Georgia at Kentucky"))
        assertEquals(Seen.SURE, seen(georgiaKentucky, "College Football", "Georgia at Kentucky"))
        // A network channel is left out when its guide shows a different matchup (the caller checks both).
        assertNull(seen(patriotsChargers, "Jets at Dolphins"))
        assertTrue(SportsDetector.isMatchup("Jets at Dolphins", sportsChannel = false))
    }

    @Test
    fun collegeNamesThatNestAreNotTakenForEachOther() {
        val rivals = game("football/college-football", side("Michigan State Spartans", "Michigan State"), side("Michigan Wolverines", "Michigan"))
        assertNull("only Michigan State plays here", seen(rivals, "Michigan State vs. Penn State"))
        assertEquals(Seen.SURE, seen(rivals, "College Football: Michigan at Michigan State"))
        val georgiaKentucky = game("football/college-football", side("Kentucky Wildcats", "Kentucky"), side("Georgia Bulldogs", "Georgia"))
        assertNull("one college name is never a guess", seen(georgiaKentucky, "College Football: Georgia Tech at Clemson"))
    }

    /** Review: the feed's names include the bare mascot, which many schools share. */
    @Test
    fun aCollegeMascotSharedByOtherSchoolsIsNotTheGame() {
        fun school(display: String, short: String, mascot: String) = Side(null, display, short, listOf(display, short, mascot), null, false)
        val georgiaAuburn = game("football/college-football", school("Auburn Tigers", "Auburn", "Tigers"), school("Georgia Bulldogs", "Georgia", "Bulldogs"))
        assertNull(seen(georgiaAuburn, "College Football: Mississippi State Bulldogs at Missouri Tigers"))
        assertFalse(GameMatcher.channelNamesGame(georgiaAuburn, "NCAAF 07: Mississippi State Bulldogs @ Missouri Tigers"))
        assertEquals(Seen.SURE, seen(georgiaAuburn, "College Football: Georgia Bulldogs at Auburn Tigers"))
        assertTrue(GameMatcher.terms(georgiaAuburn, Leagues.byId("football/college-football")!!).none { it == "%bulldogs%" || it == "%tigers%" })
        // A professional team's nickname is how guides name it ("Chiefs at Bills").
        val chiefsBills = game("football/nfl", Side(null, "Buffalo Bills", "Bills", listOf("Buffalo Bills", "Bills"), null, false),
            Side(null, "Kansas City Chiefs", "Chiefs", listOf("Kansas City Chiefs", "Chiefs"), null, false))
        assertEquals(Seen.SURE, seen(chiefsBills, "NFL Football", "Chiefs at Bills"))
    }

    @Test
    fun aRaceNeedsTheSeriesAndTheGrandPrix() {
        assertEquals(Seen.SURE, seen(race, "Formula 1: Abu Dhabi Grand Prix"))
        assertNull("another series' grand prix", seen(race, "MotoGP: Valencia Grand Prix"))
        assertNull(seen(race, "Formula 2: Abu Dhabi Feature Race"))
        assertEquals("the series alone is a guess", Seen.MAYBE, seen(race, "F1 Show"))
        assertNull(seen(race, "Abu Dhabi: City of Gold"))
    }

    @Test
    fun aFightCardNeedsBothFightersToBeSure() {
        assertEquals(Seen.MAYBE, seen(fight, "UFC Fight Night: Prelims"))
        assertEquals(Seen.SURE, seen(fight, "UFC Fight Night: Adesanya v Magomedov"))
        assertNull(seen(fight, "Adesanya: Stylebender"))
    }

    @Test
    fun aNetworkIsItsOwnChannelNotItsSisters() {
        assertTrue(GameMatcher.network("CBS", "US: CBS (WCBS) New York"))
        assertNull("its guide names no other game, so the network channel stays", seen(patriotsChargers, "NFL Football"))
        assertFalse(SportsDetector.isMatchup("NFL Football", sportsChannel = false))
        assertTrue(GameMatcher.network("FOX", "FOX 5 New York"))
        assertTrue("a local station's number", GameMatcher.network("CBS", "CBS 2 New York"))
        assertTrue(GameMatcher.network("FOX", "FOX 2 Detroit"))
        assertTrue(GameMatcher.network("USA Net", "US: USA Network HD"))
        assertTrue(GameMatcher.network("FS1", "FOX Sports 1"))
        assertTrue(GameMatcher.network("FS1", "FS1"))
        for ((network, channel) in listOf(
            "FOX" to "Fox News", "ESPN" to "ESPN 2", "ESPN" to "ESPN2", "ESPN" to "ESPNU", "CBS" to "CBS Sports Network",
            "CBS" to "CBS Reality", "FOX" to "FOX Crime", "ESPN" to "ESPN Brasil", "TNT" to "TNT Serie", "ABC" to "ABC TV",
            "NBC" to "NBC Sports Boston", "FOX" to "Foxtel",
        )) {
            assertFalse("$network: $channel", GameMatcher.network(network, channel))
        }
    }

    @Test
    fun streamingAppsAreNotChannels() {
        for (app in listOf("ESPN+", "Paramount+", "Peacock", "Apple TV", "Prime Video", "DAZN", "Netflix", "Max", "NBA League Pass", "ESPN App", "PPV")) {
            assertEquals(app, emptyList<String>(), GameMatcher.networkTerms(app))
        }
        assertEquals(listOf("usa network"), GameMatcher.networkTerms("USA Net"))
        assertEquals(listOf("telemundo"), GameMatcher.networkTerms("Tele"))
        assertEquals(listOf("cbs"), GameMatcher.networkTerms("CBS"))
        assertEquals("the channel search keeps \"ESPN2\" as one word", listOf("espn2", "espn 2"), GameMatcher.networkTerms("ESPN2"))
        assertTrue(GameMatcher.networkTerms("FS1").containsAll(listOf("fox sports 1", "fs1")))
        assertFalse(GameMatcher.network("Peacock", "Peacock 01: Arsenal v Man City"))
    }

    @Test
    fun providerEventChannelsNameBothTeams() {
        assertTrue(GameMatcher.channelNamesGame(saintsBengals, "NFL 05: Saints @ Bengals"))
        assertFalse(GameMatcher.channelNamesGame(saintsBengals, "NFL 06: Jets @ Dolphins"))
        assertFalse(GameMatcher.channelNamesGame(saintsBengals, "NFL 05: Saints"))
        assertFalse("a race has no sides to name", GameMatcher.channelNamesGame(race, "F1 Abu Dhabi"))
    }

    @Test
    fun theGuideIsSearchedForEveryNameWithAndWithoutAccents() {
        fun like(pattern: String, text: String) =
            Regex(pattern.split('%').joinToString(".*") { Regex.escape(it) }, RegexOption.IGNORE_CASE).containsMatchIn(text)
        val atletico = game("soccer/uefa.champions", side("Atlético Madrid"), side("Viking FK"))
        val terms = GameMatcher.terms(atletico, Leagues.byId("soccer/uefa.champions")!!)
        for (title in listOf("Atlético Madrid v Viking", "ATLETICO MADRID - VIKING", "Atleti v Viking FK")) assertTrue(title, terms.any { like(it, title) })
        assertFalse(terms.any { like(it, "Real Madrid v Barcelona") })
        assertTrue("every term is a LIKE pattern", terms.all { it.startsWith("%") && it.endsWith("%") })
        assertFalse("\"%viking%fk%\" adds nothing to \"%viking%\"", "%viking%fk%" in terms)
        assertTrue("a team game needs a name: the league alone finds nothing", terms.none { like(it, "Champions League Live") })

        val raceTerms = GameMatcher.terms(race, Leagues.byId("racing/f1")!!)
        assertTrue(raceTerms.any { like(it, "Formula 1: Abu Dhabi Grand Prix") } && raceTerms.any { like(it, "F1 Show") })
    }

    /** A women's league's guide says "women's"; a men's game's doesn't make it another game, the NBA's never matches the WNBA's. */
    @Test
    fun aWomensLeagueKeepsWomensProgrammes() {
        val wnba = game("basketball/wnba", side("Houston Comets", "Comets"), side("New York Liberty", "Liberty"))
        val league = Leagues.byId("basketball/wnba")!!
        assertEquals(Seen.SURE, GameMatcher.programme(wnba, league, "WNBA Women's Basketball", "Liberty at Comets"))
        val nba = game("basketball/nba", side("Houston Rockets", "Rockets"), side("New York Knicks", "Knicks"))
        assertNull(GameMatcher.programme(nba, Leagues.byId("basketball/nba")!!, "Women's Basketball", "Knicks at Rockets"))
        assertNull(GameMatcher.programme(nba, Leagues.byId("basketball/nba")!!, "WNBA Basketball", "Liberty at Comets"))
    }
}

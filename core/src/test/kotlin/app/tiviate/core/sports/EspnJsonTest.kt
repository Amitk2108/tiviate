package app.tiviate.core.sports

import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EspnJsonTest {

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun fixture(name: String): BufferedSource = javaClass.getResourceAsStream("/espn/$name.json")!!.source().buffer()

    private fun games(name: String, league: String, now: String, classes: Set<String>? = null) =
        EspnJson.games(fixture(name), league, ms(now), classes)

    @Test
    fun aFootballDayGivesTeamsScoresStateAndNetworks() {
        val (later, live) = games("eng1", "soccer/eng.1", now = "2026-11-29T14:34:00Z")
        assertEquals("401878753", later.id)
        assertEquals("soccer/eng.1", later.league)
        assertEquals(ms("2026-11-29T16:30:00Z"), later.startMs)
        assertNull(later.endMs)
        assertFalse(later.allDay)
        assertTrue(later.timeValid)
        assertEquals(GameState.PRE, later.state)
        assertNull("before the start the time comes from the date, not the feed's Eastern text", later.status)
        assertEquals("Manchester City at Arsenal", later.title)
        assertEquals(Side("359", "Arsenal", "Arsenal", listOf("Arsenal"), "0", false), later.home)
        assertEquals(Side("382", "Manchester City", "Man City", listOf("Manchester City", "Man City"), "0", false), later.away)
        assertEquals(listOf("USA Net", "Tele"), later.networks)

        assertEquals(GameState.LIVE, live.state)
        assertEquals("34'", live.status)
        assertEquals("a score can be an object with a displayValue", "1", live.home?.score)
        assertEquals(listOf("AFC Bournemouth", "Bournemouth"), live.away?.names)
        assertEquals(listOf("Peacock"), live.networks)
    }

    @Test
    fun aLiveGameKeepsTheFeedsClockAndAFinishedOneItsWinner() {
        val (live, final) = games("nfl_live", "football/nfl", now = "2026-11-29T18:50:00Z")
        assertEquals(GameState.LIVE, live.state)
        assertEquals("8:23 - 2nd", live.status)
        assertEquals("Bengals", live.home?.short)
        assertEquals("7", live.away?.score)
        assertFalse(live.home!!.winner || live.away!!.winner)

        assertEquals(GameState.POST, final.state)
        assertEquals("Final", final.status)
        assertTrue(final.home!!.winner)
        assertFalse(final.away!!.winner)
        assertEquals("24", final.home?.score)
    }

    @Test
    fun aGameWithNoSetTimeKeepsItsDayAndSaysTbd() {
        val tbd = games("nfl_live", "football/nfl", now = "2026-11-29T18:50:00Z").single { it.id == "401773001" }
        assertFalse(tbd.timeValid)
        assertEquals(ms("2027-01-03T05:00:00Z"), tbd.startMs)
        assertEquals(GameState.PRE, tbd.state)
        assertEquals("TBD", tbd.status)
    }

    @Test
    fun eachRaceSessionIsAGame() {
        val sessions = games("f1", "racing/f1", now = "2026-12-05T14:20:00Z")
        assertEquals(listOf("401839144", "401839146", "401839147"), sessions.map { it.id })
        assertEquals(
            listOf("FP1", "Qualifying", "Race").map { "Etihad Airways Abu Dhabi Grand Prix · $it" },
            sessions.map { it.title },
        )
        assertEquals(listOf(ms("2026-12-04T09:30:00Z"), ms("2026-12-05T14:00:00Z"), ms("2026-12-06T13:00:00Z")), sessions.map { it.startMs })
        assertEquals("each session's own state (the event already says Final)", listOf(GameState.POST, GameState.LIVE, GameState.PRE), sessions.map { it.state })
        assertEquals("Q2", sessions[1].status)
        assertEquals(listOf(emptyList(), listOf("Apple TV"), emptyList()), sessions.map { it.networks })
        assertTrue(sessions.all { it.home == null && it.away == null && !it.allDay })
    }

    @Test
    fun aFightCardsFightersComeFromItsName() {
        val (night, numbered) = games("ufc", "mma/ufc", now = "2026-12-01T12:00:00Z")
        assertEquals("one game per card, not per bout", "600062700", night.id)
        assertEquals(ms("2026-12-05T15:00:00Z"), night.startMs)
        // Cards list the away side first (UFC isn't home-first), so the first-named fighter is "away".
        assertEquals(Side(null, "Adesanya", "Adesanya", listOf("Adesanya"), null, false), night.away)
        assertEquals("Magomedov", night.home?.name)
        assertEquals(listOf("ESPN+", "ESPN"), night.networks)
        assertEquals("UFC Fight Night: Adesanya vs Magomedov", night.title)
        assertEquals(GameState.PRE, night.state)

        assertEquals("\"vs.\" with a dot", "Oliveira", numbered.away?.name)
        assertEquals("Lopes", numbered.home?.name)
        assertNull("no team id: fighters can't be followed", numbered.home?.id)
    }

    @Test
    fun aTennisTournamentIsOneAllDayGame() {
        val (finals, nextGen) = games("atp", "tennis/atp", now = "2026-11-18T14:00:00Z")
        assertEquals("339-2026", finals.id)
        assertTrue(finals.allDay)
        assertEquals(ms("2026-11-22T05:00:00Z"), finals.endMs)
        assertEquals(GameState.LIVE, finals.state)
        assertNull("the event's text can be a match's (\"Retired\")", finals.status)
        assertTrue(finals.home == null && finals.away == null && finals.networks.isEmpty())

        assertEquals("no status: the state comes from the dates", GameState.PRE, nextGen.state)
        val after = EspnJson.games(fixture("atp"), "tennis/atp", ms("2026-12-21T00:00:00Z"))[1]
        assertEquals(GameState.POST, after.state)
    }

    /** 0.7.4: golf tournaments, like tennis ones, are one all-day game with no sides (the players aren't teams). */
    @Test
    fun aGolfTournamentIsOneAllDayGame() {
        val json = """{"events":[{"id":"401","date":"2026-12-03T05:00Z","endDate":"2026-12-07T05:00Z","name":"Hero World Challenge",
            "competitions":[{"id":"401","date":"2026-12-03T05:00Z","status":{"type":{"state":"in","shortDetail":"Round 2 - In Progress"}},
            "competitors":[{"id":"9478","athlete":{"displayName":"Scottie Scheffler"},"score":"-9"}]}]}]}"""
        val golf = EspnJson.games(okio.Buffer().writeUtf8(json), "golf/pga", ms("2026-12-04T15:00:00Z")).single()
        assertEquals("Hero World Challenge", golf.title)
        assertTrue(golf.allDay)
        assertEquals(GameState.LIVE, golf.state)
        assertTrue(golf.home == null && golf.away == null)
    }

    /** Review: the tours' feeds also list WTA 125, ITF and Challenger events, which no guide shows. */
    @Test
    fun lowerTennisTiersAreLeftOut() {
        val json = """{"events":[
            {"id":"1","date":"2026-11-15T05:00Z","endDate":"2026-11-22T05:00Z","name":"WTA Finals"},
            {"id":"2","date":"2026-11-15T05:00Z","endDate":"2026-11-22T05:00Z","name":"WTA 125 Montevideo"},
            {"id":"3","date":"2026-11-15T05:00Z","endDate":"2026-11-22T05:00Z","name":"ITF W100 Tokyo"},
            {"id":"4","date":"2026-11-15T05:00Z","endDate":"2026-11-22T05:00Z","name":"Yokkaichi Challenger"},
            {"id":"5","date":"2026-11-15T05:00Z","endDate":"2026-11-22T05:00Z","name":"WTA 1000 Beijing"}]}"""
        val ids = EspnJson.games(okio.Buffer().writeUtf8(json), "tennis/wta", ms("2026-11-18T14:00:00Z")).map { it.id }
        assertEquals(listOf("1", "5"), ids)
    }

    @Test
    fun theCricketPanelKeepsOnlyInternationals() {
        val games = games("cricket_panel", Leagues.CRICKET_INTL, now = "2026-11-29T06:00:00Z", classes = Leagues.CRICKET_CLASSES)
        assertEquals("no first-class game, nor associates' qualifiers", listOf("1539443", "1540201"), games.map { it.id })
        val (test, t20) = games
        assertEquals(Leagues.CRICKET_INTL, test.league)
        assertEquals(GameState.LIVE, test.state)
        assertEquals("New Zealand lead by 243 runs", test.status)
        assertEquals("356 & 133/3 (46 ov)", test.home?.score)
        assertEquals(listOf("New Zealand", "NZ"), test.home?.names)
        assertEquals("India", test.away?.name)
        assertFalse("every panel game ends at 23:59Z, so length says nothing", test.allDay || t20.allDay)
        assertEquals("\"in\" before the start (\"Starts at 14:30 local time\")", GameState.PRE, t20.state)
        assertNull(t20.status)
        assertEquals("a scoreboard keeps every class", 4, EspnJson.games(fixture("cricket_panel"), "cricket/8044", ms("2026-11-29T06:00:00Z")).size)
    }

    @Test
    fun brokenOrEmptyAnswersGiveNoGames() {
        val now = ms("2026-11-29T12:00:00Z")
        for (answer in listOf(
            "", "{}", "[]", """{"events":[]}""", """{"events":"none","scores":{}}""",
            "<!DOCTYPE html><html><body>Access Denied</body></html>",
            """{"code":400,"message":"Failed to get events endpoint."}""",
            """{"events":[{"id":"1","name":"No date"},{"date":"2026-11-29T16:30Z","name":"No id"}]}""",
            """{"events":[}""",
        )) {
            assertEquals(answer, emptyList<Game>(), EspnJson.games(Buffer().writeUtf8(answer), "soccer/eng.1", now))
        }
        val odd = """{"events":[{"id":"7","date":"2026-11-29T16:30Z","name":"A at B","competitions":[{"competitors":"x","status":7,"broadcasts":[{"names":"FOX"}]}]}]}"""
        assertEquals("fields of the wrong type are skipped", listOf("7"), EspnJson.games(Buffer().writeUtf8(odd), "soccer/eng.1", now).map { it.id })
    }

    @Test
    fun aCutOffAnswerIsAnErrorNotAnEmptyDay() {
        val reset = object : Source by Buffer() {
            override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("connection reset")
        }
        assertThrows(IOException::class.java) { EspnJson.games(reset.buffer(), "soccer/eng.1", 0L) }
    }

    @Test
    fun easternDatesCoverTheLocalDays() {
        fun days(zone: String, first: String, afterLast: String): List<String> {
            val z = ZoneId.of(zone)
            fun start(day: String) = LocalDate.parse(day).atStartOfDay(z).toInstant().toEpochMilli()
            return EspnDays.covering(start(first), start(afterLast))
        }
        assertEquals(listOf("20261128", "20261129", "20261130"), days("America/New_York", "2026-11-28", "2026-12-01"))
        assertEquals(listOf("20261127", "20261128", "20261129", "20261130"), days("Europe/London", "2026-11-28", "2026-12-01"))
        assertEquals(listOf("20261127", "20261128", "20261129", "20261130"), days("Australia/Sydney", "2026-11-28", "2026-12-01"))
        assertEquals(listOf("20261128", "20261129", "20261130", "20261201"), days("America/Los_Angeles", "2026-11-28", "2026-12-01"))
        assertEquals("across the US clock change", listOf("20260306", "20260307", "20260308", "20260309"), days("Europe/London", "2026-03-07", "2026-03-10"))
        assertEquals(emptyList<String>(), EspnDays.covering(1_000L, 1_000L))
    }

    /** My teams: a team's schedule reads like a scoreboard, with the team's record, its place, logos and its own channels. */
    @Test
    fun aTeamScheduleGivesItsRecordPlaceAndGames() {
        val season = EspnJson.season(fixture("nhl_schedule"), "hockey/nhl", ms("2026-12-25T12:00:00Z"))
        assertEquals("18-12-8", season.record)
        assertEquals("4th in Atlantic Division", season.standing)
        val (played, next) = season.games
        assertEquals(GameState.POST, played.state)
        assertEquals("a score object's displayValue", "4", played.home?.score)
        assertTrue(played.home!!.winner)
        assertEquals("https://a.espncdn.com/i/teamlogos/nhl/500/mtl.png", played.away?.logo)
        assertEquals(GameState.PRE, next.state)
        assertEquals("Canadiens", next.home?.short)
        assertEquals(listOf("TSN2", "SN"), next.networks)
        assertEquals("the home market is the team's own channel", listOf("TSN2"), next.teamNetworks)
    }

    @Test
    fun aBrokenScheduleIsAnEmptySeason() {
        assertEquals(TeamSeason(null, null, emptyList()), EspnJson.season(Buffer().writeUtf8("{\"events\":[{"), "hockey/nhl", 0L))
    }
}

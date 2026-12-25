package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.match.Seen
import app.tiviate.core.sports.GameState
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Scores from ESPN's scoreboards (a local server here) on a Sunday afternoon in London, matched to the viewer's channels. */
@RunWith(AndroidJUnit4::class)
class SportsScoresTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()
    private val store = SettingsStore.forFile(
        File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "settings-scores-${System.nanoTime()}.preferences_pb"),
    )
    private val server = MockWebServer()
    /** What was asked, as "league|yyyyMMdd". */
    private val asked = CopyOnWriteArrayList<String>()
    /** Answers by "league|yyyyMMdd"; any other day has no games. */
    private val answers = HashMap<String, () -> MockResponse>()
    private var now = 1_795_964_400_000L // 2026-11-29T15:00:00Z, Sunday
    private var zone = TimeZone.getTimeZone("Europe/London")
    private val scores = SportsScores(db, OkHttpClient(), store, guideVersion = { 1L }, clock = { now }, zone = { zone }, country = { "GB" })
    private val espn = SportsEndpoints.espn
    private val cricket = SportsEndpoints.cricket
    private val standings = SportsEndpoints.standings

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath.startsWith("/standings/")) {
                    asked += "standings"
                    return answers["standings"]?.invoke() ?: MockResponse().setBody("{}")
                }
                val key = url.encodedPath.removePrefix("/espn/").removeSuffix("/scoreboard") + "|" + url.queryParameter("dates")
                asked += key
                return answers[key]?.invoke() ?: MockResponse().setBody("""{"events":[]}""")
            }
        }
        server.start()
        SportsEndpoints.espn = server.url("/espn").toString()
        SportsEndpoints.cricket = server.url("/espn/cricket/scorepanel").toString()
        SportsEndpoints.standings = server.url("/standings").toString()
    }

    @After
    fun tearDown() {
        SportsEndpoints.espn = espn
        SportsEndpoints.cricket = cricket
        SportsEndpoints.standings = standings
        server.shutdown()
        db.close()
    }

    @Test
    fun nothingIsAskedWhileScoresAreOff() = runBlocking {
        store.update { it.copy(sports = it.sports.copy(sportsLeagues = setOf("soccer/eng.1"), sportsTeams = setOf("soccer/eng.1\u001F359\u001FArsenal"))) }
        assertNull(scores.board(null, SportsDay.TODAY))
        assertNull(scores.board(null, SportsDay.TOMORROW))
        assertEquals("ESPN is never asked", 0, server.requestCount)
    }

    @Test
    fun aDayAsksItsEasternDatesOnceWhileFresh() = runBlocking {
        scoresOn("soccer/eng.1")
        // London's Sunday is Saturday 7 pm to Sunday 7 pm in New York; a game spanning both (a Test, a race weekend) comes back twice.
        val game = event("1", at = now + 90 * MIN, home = ARSENAL, away = CHELSEA)
        answers["soccer/eng.1|20261128"] = day(game)
        answers["soccer/eng.1|20261129"] = day(game)
        val board = scores.board(null, SportsDay.TODAY)!!
        assertEquals(listOf("soccer/eng.1|20261128", "soccer/eng.1|20261129"), asked.sorted())
        assertEquals("one card, not one per date", listOf("1"), board.leagues.single().second.map { it.game.id })
        assertFalse(board.failed)

        now += 10 * MIN
        scores.board(null, SportsDay.TODAY)
        assertEquals("still fresh", 2, asked.size)
        now += 6 * MIN
        scores.board(null, SportsDay.TODAY)
        assertEquals("today's date again after 15 minutes; Saturday's keeps", listOf("soccer/eng.1|20261128", "soccer/eng.1|20261129", "soccer/eng.1|20261129"), asked.sorted())
    }

    @Test
    fun aLiveGameIsAskedAgainAfterAMinute() = runBlocking {
        scoresOn("soccer/eng.1")
        answers["soccer/eng.1|20261129"] = day(event("1", at = now - 30 * MIN, home = ARSENAL, away = CHELSEA, state = "in", detail = "30'"))
        val game = scores.board(null, SportsDay.TODAY)!!.leagues.single().second.single().game
        assertEquals(GameState.LIVE, game.state)
        assertEquals("30'", game.status)
        now += 30_000
        scores.board(null, SportsDay.TODAY)
        assertEquals(2, asked.size)
        now += 31_000
        scores.board(null, SportsDay.TODAY)
        assertEquals("only the day with the live game", listOf("soccer/eng.1|20261128", "soccer/eng.1|20261129", "soccer/eng.1|20261129"), asked.sorted())
    }

    @Test
    fun theChannelWhoseGuideNamesBothTeamsShowsIt() = runBlocking {
        scoresOn("soccer/eng.1")
        val (pid, src) = playlist()
        channels(pid, "Beacon Sports" to "$src:b", "Aurora News" to "$src:a", "Cobalt Movies" to "$src:c")
        db.epg().insertProgrammes(
            listOf(
                programme("$src:b", "Premier League", now - 40 * MIN, subtitle = "Arsenal v Chelsea"),
                programme("$src:a", "Arsenal v Chelsea - Highlights", now - 40 * MIN),
                programme("$src:c", "Arsenal v Chelsea", now - 14 * HOUR), // ended long ago
            ),
        )
        answers["soccer/eng.1|20261129"] = day(event("1", at = now - 30 * MIN, home = ARSENAL, away = CHELSEA, state = "in"))
        val board = scores.board(pid, SportsDay.TODAY)!!
        val game = board.leagues.single().second.single()
        assertEquals(listOf("Beacon Sports" to Seen.SURE), game.channels.map { it.channel.name to it.seen })
        assertEquals("the guide row leaves it out", setOf(game.channels.single().programme!!.id), board.seenProgrammes)
    }

    /** Tevium idea (0.7.4, on by default since 0.7.7): "Best quality first" lists a game's channels 4K, FHD, HD, untagged, SD. */
    @Test
    fun bestQualityFirstListsAGamesChannelsFrom4kDown() = runBlocking {
        scoresOn("soccer/eng.1")
        val (pid, src) = playlist()
        channels(pid, "Beacon Sports SD" to "$src:s", "Beacon Sports HD" to "$src:h", "Beacon Sports 4K" to "$src:k")
        db.epg().insertProgrammes(listOf("s", "h", "k").map { programme("$src:$it", "Premier League", now - 40 * MIN, subtitle = "Arsenal v Chelsea") })
        answers["soccer/eng.1|20261129"] = day(event("1", at = now - 30 * MIN, home = ARSENAL, away = CHELSEA, state = "in"))
        suspend fun names() = scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single().channels.map { it.channel.name }
        assertEquals("on by default since 0.7.7", listOf("Beacon Sports 4K", "Beacon Sports HD", "Beacon Sports SD"), names())
        store.update { it.copy(sports = it.sports.copy(sportsBestQuality = false)) }
        assertEquals("off: the list's own order, at once, not after the 10-minute cache", listOf("Beacon Sports SD", "Beacon Sports HD", "Beacon Sports 4K"), names())
    }

    @Test
    fun aNetworkChannelShowingAnotherGameIsLeftOut() = runBlocking {
        scoresOn("football/nfl")
        val (pid, src) = playlist()
        channels(pid, "US: CBS (WCBS) New York" to "$src:ny", "CBS Miami" to "$src:mia", "CBS Sports Network" to "$src:cbssn")
        val kickoff = now + 60 * MIN
        db.epg().insertProgrammes(
            listOf(
                programme("$src:ny", "NFL Football", kickoff - 10 * MIN),
                // US guides put the matchup in the sub-title: this station has another game.
                programme("$src:mia", "NFL Football", kickoff - 10 * MIN, subtitle = "Jets at Dolphins"),
                programme("$src:cbssn", "NFL Football", kickoff - 10 * MIN),
            ),
        )
        answers["football/nfl|20261129"] = day(event("2", at = kickoff, home = CHARGERS, away = PATRIOTS, networks = listOf("CBS")))
        val game = scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single()
        assertEquals(listOf("US: CBS (WCBS) New York" to Seen.MAYBE), game.channels.map { it.channel.name to it.seen })
    }

    @Test
    fun aFailedRefreshKeepsTheLastScores() = runBlocking {
        scoresOn("soccer/eng.1")
        answers["soccer/eng.1|20261129"] = day(event("1", at = now - 30 * MIN, home = ARSENAL, away = CHELSEA, state = "in", detail = "30'"))
        assertFalse(scores.board(null, SportsDay.TODAY)!!.failed)
        answers["soccer/eng.1|20261129"] = { MockResponse().setResponseCode(503) }
        now += 61_000
        val board = scores.board(null, SportsDay.TODAY)!!
        assertTrue(board.failed)
        assertEquals("30'", board.leagues.single().second.single().game.status)
    }

    @Test
    fun aDayThatFailedIsAskedAgainAfterAMinute() = runBlocking {
        scoresOn("soccer/eng.1")
        answers["soccer/eng.1|20261128"] = { MockResponse().setResponseCode(503) }
        assertTrue(scores.board(null, SportsDay.TODAY)!!.failed)
        answers.remove("soccer/eng.1|20261128")
        now += 61_000
        assertFalse("not 6 hours later, as for a past day that loaded", scores.board(null, SportsDay.TODAY)!!.failed)
    }

    @Test
    fun whenESPNCantBeReachedTheRestOfTheRoundIsLeftOut() = runBlocking {
        scoresOn("soccer/eng.1", "soccer/esp.1", "soccer/ger.1")
        listOf("eng.1", "esp.1").forEach { l ->
            listOf("20261128", "20261129").forEach { d -> answers["soccer/$l|$d"] = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) } }
        }
        val board = scores.board(null, SportsDay.TODAY)!!
        assertTrue(board.failed)
        assertTrue("no long wait for the other leagues", asked.none { it.startsWith("soccer/ger.1|") })
    }

    @Test
    fun aFollowedTeamsGamesComeFirstFromEveryDay() = runBlocking {
        scoresOn("soccer/esp.1") // Arsenal's own league isn't even picked
        store.update { it.copy(sports = it.sports.copy(sportsTeams = setOf("soccer/eng.1\u001F359\u001FArsenal"))) }
        answers["soccer/eng.1|20261128"] = day(event("10", at = now - 24 * HOUR, home = ARSENAL, away = CHELSEA, state = "post", detail = "FT"))
        answers["soccer/eng.1|20261129"] = day(event("11", at = now + 2 * HOUR, home = CITY, away = BOURNEMOUTH))
        answers["soccer/uefa.champions|20261130"] = day(event("12", at = now + 24 * HOUR, home = BAYERN, away = ARSENAL))
        val board = scores.board(null, SportsDay.TODAY)!!
        assertEquals("tomorrow's Champions League game, then yesterday's result", listOf("12", "10"), board.mine.map { it.game.id })
        assertEquals(setOf("359"), board.mine.first().followed)
        assertTrue("its cups and Europe are asked too", asked.any { it.startsWith("soccer/eng.fa|") } && asked.any { it.startsWith("soccer/uefa.europa|") })
        assertEquals("rows are for the leagues picked", emptyList<String>(), board.leagues.map { it.first.id })

        val champions = board.mine.first()
        assertFalse("one follow covers every competition", scores.toggleFollow(champions.game, champions.game.away!!))
        assertEquals(emptySet<String>(), store.settings.first().sports.sportsTeams)
        assertTrue(scores.toggleFollow(champions.game, champions.game.home!!))
        assertEquals(listOf(FollowedTeam("soccer/uefa.champions", "132", "Bayern Munich")), SportsScores.followed(store.settings.first()))
    }

    @Test
    fun aGameWithNoSetTimeKeepsItsEasternDayAndIsNotLookedUp() = runBlocking {
        zone = TimeZone.getTimeZone("America/Los_Angeles") // 07:00 on Sunday
        scoresOn("football/nfl")
        val (pid, src) = playlist()
        channels(pid, "Beacon Sports" to "$src:b")
        // Dated midnight in New York on Monday: 9 pm on Sunday in Los Angeles.
        val dated = now + 14 * HOUR
        db.epg().insertProgrammes(listOf(programme("$src:b", "Patriots at Chargers", dated - 30 * MIN)))
        answers["football/nfl|20261130"] = day(event("3", at = dated, home = CHARGERS, away = PATRIOTS, detail = "TBD", timeValid = false))
        assertEquals(emptyList<String>(), scores.board(pid, SportsDay.TODAY)!!.leagues.map { it.first.id })
        val game = scores.board(pid, SportsDay.TOMORROW)!!.leagues.single().second.single()
        assertEquals("TBD", game.game.status)
        assertEquals("not matched by a made-up time", emptyList<GameChannel>(), game.channels)
    }

    /** Review: a tournament is "in" all week, with nothing to update by the minute: its day keeps the usual 15 minutes. */
    @Test
    fun aTennisTournamentIsNotAskedAgainEveryMinute() = runBlocking {
        scoresOn("tennis/atp")
        answers["tennis/atp|20261129"] = day(tournament("339", from = now - 3 * 24 * HOUR, state = "in"))
        assertEquals(GameState.LIVE, scores.board(null, SportsDay.TODAY)!!.leagues.single().second.single().game.state)
        val first = asked.size
        now += 2 * MIN
        scores.board(null, SportsDay.TODAY)
        assertEquals("not again after a minute", first, asked.size)
    }

    /** Review: a tournament starts on a date (midnight in New York), which west of New York is still that day, not the evening before. */
    @Test
    fun aTournamentStartingTomorrowIsTomorrowsWestOfNewYork() = runBlocking {
        zone = TimeZone.getTimeZone("America/Los_Angeles") // 07:00 on Sunday
        scoresOn("tennis/atp")
        answers["tennis/atp|20261130"] = day(tournament("8013", from = now + 14 * HOUR)) // Monday 05:00Z: Sunday 21:00 here
        assertEquals(emptyList<String>(), scores.board(null, SportsDay.TODAY)!!.leagues.flatMap { it.second }.map { it.game.id })
        assertEquals(listOf("8013"), scores.board(null, SportsDay.TOMORROW)!!.leagues.single().second.map { it.game.id })
    }

    /** The channel picked in Choose a channel comes first, and OK plays it. */
    @Test
    fun aPickedChannelComesFirstAndSaysSo() = runBlocking {
        scoresOn("soccer/eng.1")
        val (pid, src) = playlist()
        channels(pid, "Beacon Sports" to "$src:b", "Cobalt Sports" to "$src:c")
        db.epg().insertProgrammes(listOf("b", "c").map { programme("$src:$it", "Premier League", now - 40 * MIN, subtitle = "Arsenal v Chelsea") })
        answers["soccer/eng.1|20261129"] = day(event("1", at = now - 30 * MIN, home = ARSENAL, away = CHELSEA, state = "in"))
        val before = scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single()
        assertEquals(listOf("Beacon Sports", "Cobalt Sports"), before.channels.map { it.channel.name })
        assertEquals(listOf(Why.GUIDE, Why.GUIDE), before.channels.map { it.why })
        scores.rememberPick(before.game, null, before.channels[1].channel)
        val after = scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single()
        assertEquals(listOf("Cobalt Sports" to Why.PICKED, "Beacon Sports" to Why.GUIDE), after.channels.map { it.channel.name to it.why })
    }

    /** The player's "This game": the game the playing channel shows, with its other channels. */
    @Test
    fun theGameOnAChannelIsFound() = runBlocking {
        scoresOn("soccer/eng.1")
        val (pid, src) = playlist()
        channels(pid, "Beacon Sports" to "$src:b", "Cobalt Sports" to "$src:c", "Aurora News" to "$src:a")
        db.epg().insertProgrammes(listOf("b", "c").map { programme("$src:$it", "Premier League", now - 40 * MIN, subtitle = "Arsenal v Chelsea") })
        answers["soccer/eng.1|20261129"] = day(event("1", at = now - 30 * MIN, home = ARSENAL, away = CHELSEA, state = "in"))
        val all = db.channels().allInPlaylist(pid).associateBy { it.name }
        val game = scores.gameOn(all.getValue("Beacon Sports"))!!
        assertEquals(listOf("Beacon Sports", "Cobalt Sports"), game.channels.map { it.channel.name })
        assertNull(scores.gameOn(all.getValue("Aurora News")))
    }

    /** A side's own (home or away market) network says so; a national one is the broadcaster the feed lists. */
    @Test
    fun aNetworkChannelSaysWhichBroadcasterItIs() = runBlocking {
        scoresOn("hockey/nhl")
        val (pid, src) = playlist()
        channels(pid, "CA: TSN 2" to "$src:t", "CA: Sportsnet" to "$src:s", "US: TSN 2" to "$src:u")
        answers["hockey/nhl|20261129"] = day(event("5", at = now + 60 * MIN, home = HABS, away = LEAFS, networks = listOf("SN"), teamNetworks = listOf("TSN2")))
        val game = scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single()
        assertEquals(
            "not the US-tagged copy",
            listOf(Triple("CA: Sportsnet", Why.NETWORK, "SN"), Triple("CA: TSN 2", Why.TEAM, "TSN2")),
            game.channels.map { Triple(it.channel.name, it.why, it.network) }.sortedBy { it.first },
        )
    }

    @Test
    fun aGameWithoutChannelsSaysWhy() = runBlocking {
        scoresOn("hockey/nhl")
        val (pid, src) = playlist()
        channels(pid, "Beacon Sports" to "$src:b")
        db.channels().insertAll(listOf(channel(pid, "Hidden Sports", "$src:h", hidden = true)))
        db.epg().insertProgrammes(listOf(programme("$src:h", "NHL Hockey", now + 50 * MIN, subtitle = "Maple Leafs at Canadiens")))
        val bruins = Team("1", "Boston Bruins", "Bruins")
        val rangers = Team("13", "New York Rangers", "Rangers")
        val kings = Team("8", "Los Angeles Kings", "Kings")
        val ducks = Team("25", "Anaheim Ducks", "Ducks")
        answers["hockey/nhl|20261129"] = day(
            event("6", at = now + 60 * MIN, home = HABS, away = LEAFS),
            event("7", at = now + 60 * MIN, home = rangers, away = bruins, networks = listOf("MSG", "ESPN+")),
            event("8", at = now + 60 * MIN, home = ducks, away = kings),
        )
        val games = scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.associateBy { it.game.id }
        assertEquals(NoChannel.HIDDEN, games.getValue("6").noChannel)
        assertEquals(NoChannel.NO_BROADCASTER, games.getValue("7").noChannel)
        assertEquals(NoChannel.NO_GUIDE, games.getValue("8").noChannel)
    }

    /** "TSN 1 4K / FHD / HD / SD" are one channel among the top suggestions; their other copies come after. */
    @Test
    fun qualityCopiesDontCrowdOutOtherChannels() = runBlocking {
        scoresOn("soccer/eng.1")
        val (pid, src) = playlist()
        channels(pid, "TSN 1 SD" to "$src:1", "TSN 1 HD" to "$src:2", "TSN 1 FHD" to "$src:3", "TSN 1 4K" to "$src:4", "TSN 2" to "$src:5")
        db.epg().insertProgrammes((1..5).map { programme("$src:$it", "Premier League", now - 40 * MIN, subtitle = "Arsenal v Chelsea") })
        answers["soccer/eng.1|20261129"] = day(event("1", at = now - 30 * MIN, home = ARSENAL, away = CHELSEA, state = "in"))
        val names = scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single().channels.map { it.channel.name }
        assertEquals(listOf("TSN 1 4K", "TSN 2", "TSN 1 FHD", "TSN 1 HD", "TSN 1 SD"), names)
    }

    /** Settings → Sports: channels of the viewer's countries first, and games looked for in the playlist chosen there. */
    @Test
    fun preferredCountriesAndPlaylistComeFirst() = runBlocking {
        scoresOn("soccer/eng.1")
        val (pid, src) = playlist()
        channels(pid, "UK: Beacon Sports" to "$src:uk", "US: Beacon Sports" to "$src:us", "Aurora Sports" to "$src:a")
        db.epg().insertProgrammes(listOf("uk", "us", "a").map { programme("$src:$it", "Premier League", now - 40 * MIN, subtitle = "Arsenal v Chelsea") })
        answers["soccer/eng.1|20261129"] = day(event("1", at = now - 30 * MIN, home = ARSENAL, away = CHELSEA, state = "in"))
        store.update { it.copy(sports = it.sports.copy(sportsCountries = setOf("US"))) }
        val names = scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single().channels.map { it.channel.name }
        assertEquals("US: Beacon Sports", names.first())

        val other = db.playlists().insert(PlaylistEntity(name = "Q", type = PlaylistType.M3U_URL, url = "v"))
        db.channels().insertAll(listOf(channel(other, "Zinc Sports", "$src:uk")))
        store.update { it.copy(sports = it.sports.copy(sportsPlaylistId = other)) }
        assertEquals(listOf("Zinc Sports"), scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single().channels.map { it.channel.name })
        store.update { it.copy(sports = it.sports.copy(sportsPlaylistId = 999)) }
        assertEquals("a playlist that is gone: the one in use", 3, scores.board(pid, SportsDay.TODAY)!!.leagues.single().second.single().channels.size)
    }

    /** Standings and a team's season: only with scores on, kept a while, none for a league without a table. */
    @Test
    fun standingsAndTeamSeasonsAreAskedOnlyWithScoresOn() = runBlocking {
        assertNull(scores.standings("hockey/nhl"))
        assertNull(scores.season("hockey/nhl", "10"))
        assertEquals(0, server.requestCount)
        scoresOn("hockey/nhl")
        answers["standings"] = { MockResponse().setBody("""{"children":[{"name":"East","standings":{"entries":[{"team":{"id":"10","displayName":"Montreal Canadiens"},"stats":[]}]}}]}""") }
        answers["hockey/nhl/teams/10/schedule|null"] = {
            MockResponse().setBody("""{"team":{"recordSummary":"18-12-8"},"events":[${event("9", at = now + HOUR, home = HABS, away = LEAFS)}]}""")
        }
        assertEquals(listOf("Montreal Canadiens"), scores.standings("hockey/nhl")!!.groups.single().rows.map { it.name })
        scores.standings("hockey/nhl")
        assertEquals("kept", 1, asked.count { it == "standings" })
        assertNull("a race has no table, and isn't asked", scores.standings("racing/f1"))
        val season = scores.season("hockey/nhl", "10")!!
        assertEquals("18-12-8", season.record)
        assertEquals(listOf("9"), season.games.map { it.id })
    }

    @Test
    fun alertsWhileClosedAskEachLeagueOfTheFollowedTeamsOnceForTheirGames() = runBlocking {
        store.update { it.copy(sports = it.sports.copy(sportsTeams = setOf("soccer/eng.1\u001F359\u001FArsenal"))) }
        assertNull("scores off: nothing asked", scores.followedNow())
        assertEquals(0, server.requestCount)

        scoresOn("soccer/esp.1", "football/nfl") // the leagues picked aren't asked: only the followed team's
        store.update { it.copy(sports = it.sports.copy(sportsTeams = setOf("soccer/eng.1\u001F359\u001FArsenal"))) }
        answers["soccer/eng.1|20261129"] = day(
            event("1", at = now + 10 * MIN, home = ARSENAL, away = CHELSEA),
            event("2", at = now + 10 * MIN, home = CITY, away = BOURNEMOUTH),
        )
        assertEquals("the followed team's game only", listOf("1"), scores.followedNow()!!.map { it.id })
        assertTrue("today in New York only, once per league", asked.all { it.endsWith("|20261129") } && asked.size == asked.distinct().size)
        assertTrue("its cups and Europe too", "soccer/eng.1|20261129" in asked && asked.any { it.startsWith("soccer/uefa.champions|") })
        assertFalse(asked.any { it.startsWith("soccer/esp.1|") || it.startsWith("football/nfl|") })

        // 1 am in New York: yesterday's late games too.
        asked.clear()
        now = 1_796_018_400_000L // 2026-11-30T06:00:00Z = 01:00 in New York
        scores.followedNow()
        assertTrue(asked.any { it.endsWith("|20261129") } && asked.any { it.endsWith("|20261130") })

        answers["soccer/eng.1|20261130"] = { MockResponse().setResponseCode(500) }
        assertNull("a failed request: no look this time", scores.followedNow())
    }

    private fun channel(pid: Long, name: String, ref: String, hidden: Boolean = false) = ChannelEntity(
        playlistId = pid, stableKey = name, number = 99, name = name, groupName = null, logoUrl = null, streamUrl = "x$name",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = ref, logoFallback = null,
        catchupDays = null, sortIndex = 99, syncStamp = 1, hidden = hidden,
    )

    private fun tournament(id: String, from: Long, state: String = "pre") =
        """{"id":"$id","date":"${iso(from)}","endDate":"${iso(from + 6 * 24 * HOUR)}","name":"ATP Finals","status":{"type":{"state":"$state"}}}"""

    private suspend fun scoresOn(vararg leagues: String) = store.update { it.copy(sports = it.sports.copy(sportsScores = true, sportsLeagues = leagues.toSet())) }

    private suspend fun playlist(): Pair<Long, Long> =
        db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u")) to
            db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))

    private suspend fun channels(pid: Long, vararg named: Pair<String, String>) = db.channels().insertAll(
        named.mapIndexed { i, (name, ref) ->
            ChannelEntity(
                playlistId = pid, stableKey = name, number = i + 1, name = name, groupName = null, logoUrl = null, streamUrl = "s$i",
                tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = ref, logoFallback = null,
                catchupDays = null, sortIndex = i + 1, syncStamp = 1,
            )
        },
    )

    /** Two hours from [start]. */
    private fun programme(ref: String, title: String, start: Long, subtitle: String? = null) = ProgrammeEntity(
        sourceId = ref.substringBefore(':').toLong(), epgRef = ref, startMs = start, stopMs = start + 2 * HOUR, title = title,
        subtitle = subtitle, generation = 0,
    )

    private class Team(val id: String, val name: String, val short: String = name)

    /** One game as a scoreboard has it, trimmed to what Tiviate reads. */
    private fun event(
        id: String, at: Long, home: Team, away: Team, state: String = "pre", detail: String = "Scheduled",
        networks: List<String> = emptyList(), timeValid: Boolean = true, teamNetworks: List<String> = emptyList(),
    ) = """{"id":"$id","date":"${iso(at)}","name":"${away.name} at ${home.name}",
        "competitions":[{"timeValid":$timeValid,"status":{"type":{"state":"$state","shortDetail":"$detail"}},
        "competitors":[${side(home, "home")},${side(away, "away")}],
        "broadcasts":[{"market":"national","names":[${networks.joinToString { "\"$it\"" }}]},{"market":"home","names":[${teamNetworks.joinToString { "\"$it\"" }}]}]}]}"""

    private fun side(t: Team, at: String) =
        """{"homeAway":"$at","score":"0","team":{"id":"${t.id}","displayName":"${t.name}","shortDisplayName":"${t.short}"}}"""

    private fun day(vararg events: String): () -> MockResponse = { MockResponse().setBody("""{"events":[${events.joinToString(",")}]}""") }

    private fun iso(ms: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    private companion object {
        const val MIN = 60_000L
        const val HOUR = 3_600_000L
        val ARSENAL = Team("359", "Arsenal")
        val CHELSEA = Team("363", "Chelsea")
        val CITY = Team("382", "Manchester City", "Man City")
        val BOURNEMOUTH = Team("349", "AFC Bournemouth", "Bournemouth")
        val BAYERN = Team("132", "Bayern Munich")
        val CHARGERS = Team("24", "Los Angeles Chargers", "Chargers")
        val PATRIOTS = Team("17", "New England Patriots", "Patriots")
        val HABS = Team("10", "Montreal Canadiens", "Canadiens")
        val LEAFS = Team("21", "Toronto Maple Leafs", "Maple Leafs")
    }
}

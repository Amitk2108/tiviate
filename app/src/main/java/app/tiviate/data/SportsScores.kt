package app.tiviate.data

import androidx.sqlite.db.SimpleSQLiteQuery
import app.tiviate.core.match.ChannelCountry
import app.tiviate.core.match.GameMatcher
import app.tiviate.core.match.NameNormalizer
import app.tiviate.core.match.QualityTag
import app.tiviate.core.match.Seen
import app.tiviate.core.match.SportsDetector
import app.tiviate.core.sports.EspnDays
import app.tiviate.core.sports.EspnJson
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.League
import app.tiviate.core.sports.Leagues
import app.tiviate.core.sports.Networks
import app.tiviate.core.sports.Side
import app.tiviate.core.sports.TeamSeason
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.chunkedIn
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Where ESPN's public scoreboards live (tests point them at a local server). */
object SportsEndpoints {
    @Volatile var espn = "https://site.api.espn.com/apis/site/v2/sports"
    @Volatile var cricket = "https://site.web.api.espn.com/apis/site/v2/sports/cricket/scorepanel"
    @Volatile var standings = "https://site.api.espn.com/apis/v2/sports"
}

/** The board's day tabs. */
enum class SportsDay(val offset: Int, override val english: String) : Labelled {
    YESTERDAY(-1, "Yesterday"), TODAY(0, "Today"), TOMORROW(1, "Tomorrow"),
}

/** Why a channel is suggested: the viewer's pick, the guide then, its name, a side's own channel, a broadcaster the feed lists. */
enum class Why { PICKED, GUIDE, NAMED, TEAM, NETWORK }

/** Why a game has no channel: no guide programme for it then, only channels the viewer hid, no channel for its broadcasters. */
enum class NoChannel { NO_GUIDE, HIDDEN, NO_BROADCASTER }

/** A channel for a game, SHOWING IT ([Seen.SURE]) or MAYBE, the guide programme that says so (none for a channel's own name), and [why]. */
data class GameChannel(val channel: ChannelEntity, val seen: Seen, val programme: ProgrammeEntity?, val why: Why = Why.GUIDE, val network: String? = null)

/**
 * A card: [channels] best first (12 at most, then other copies of those), [followed] the ids of its sides the viewer follows,
 * [dayMs] a time on its local day (a game with no set time is on its US-Eastern date), [noChannel] why none was found.
 */
data class BoardGame(
    val game: Game, val league: League, val channels: List<GameChannel>, val followed: Set<String>, val dayMs: Long, val noChannel: NoChannel? = null,
)

/**
 * One day: My teams (their games from yesterday to tomorrow), then a row per picked league with games, live leagues
 * first. [failed]: a league's day couldn't be updated and shows its last games; [seenProgrammes]: guide programmes
 * shown as SHOWING IT, which the guide's own rows leave out.
 */
data class SportsBoard(val mine: List<BoardGame>, val leagues: List<Pair<League, List<BoardGame>>>, val failed: Boolean, val seenProgrammes: Set<Long>)

data class FollowedTeam(val league: String, val teamId: String, val name: String) {
    /** As [AppSettings.sports.sportsTeams] keeps it. */
    val stored: String get() = listOf(league, teamId, name).joinToString("\u001F")
}

/**
 * Scores and fixtures of the viewer's leagues from ESPN's public scoreboards, matched to the playlist's channels.
 * Off by default: until Settings → Sports turns it on nothing at all is sent. Asked only while Sports is on screen
 * (the screen calls [board]); answers stay in memory, per league and US-Eastern day, until stale (see [ttl]).
 */
class SportsScores(
    private val db: TiviateDatabase,
    http: OkHttpClient,
    private val settings: SettingsStore,
    private val guideVersion: suspend () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = TimeZone::getDefault,
    private val country: () -> String = { Locale.getDefault().country },
) {
    // An unreachable ESPN must not keep Sports on "Loading…" for long.
    private val http = http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()

    private class Fetched(val atMs: Long, val games: List<Game>, val ok: Boolean)
    private class Matched(val atMs: Long, val channels: List<GameChannel>, val none: NoChannel?)

    /** By "league|yyyyMMdd". */
    private val fetched = ConcurrentHashMap<String, Fetched>()
    /** By "gameId|state", for [matchedFor] (playlist, guide version). */
    private val matched = HashMap<String, Matched>()
    private var matchedFor: List<Any>? = null
    // One board at a time, so two refreshes never ask for the same days.
    private val lock = Mutex()

    /** The board for [day], or null while scores are off (then nothing is asked). Without [playlistId] no channels are looked up. */
    suspend fun board(playlistId: Long?, day: SportsDay): SportsBoard? = withContext(Dispatchers.IO) {
        val s = settings.settings.first()
        if (!s.sports.sportsScores) return@withContext null
        // Settings → Sports → the playlist to look in, while it is there and on.
        val pid = playlistId?.let { s.sports.sportsPlaylistId?.takeIf { id -> db.playlists().get(id)?.enabled == true } ?: it }
        lock.withLock { build(s, pid, day) }
    }

    private val tables = ConcurrentHashMap<String, Pair<Long, Standings>>()
    private val seasons = ConcurrentHashMap<String, Pair<Long, TeamSeason>>()

    /** [league]'s table (Sports → Standings), kept 15 minutes; null while scores are off, for leagues without one, or when it can't be had. */
    suspend fun standings(league: String): Standings? = withContext(Dispatchers.IO) {
        if (!settings.settings.first().sports.sportsScores || !hasTable(league)) return@withContext null
        tables[league]?.takeIf { clock() - it.first < 15 * MIN }?.let { return@withContext it.second }
        get("${SportsEndpoints.standings}/$league/standings") { Standings.parse(it.string()) }?.also { tables[league] = clock() to it }
    }

    /** A followed team's season (My teams): record, place and every game; kept 30 minutes, null while scores are off. */
    suspend fun season(league: String, teamId: String): TeamSeason? = withContext(Dispatchers.IO) {
        if (!settings.settings.first().sports.sportsScores) return@withContext null
        val key = "$league|$teamId"
        seasons[key]?.takeIf { clock() - it.first < 30 * MIN }?.let { return@withContext it.second }
        get("${SportsEndpoints.espn}/$league/teams/$teamId/schedule") { EspnJson.season(it.source(), league, clock()) }?.also { seasons[key] = clock() to it }
    }

    private fun <T> get(url: String, read: (okhttp3.ResponseBody) -> T): T? = runCatching {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            read(r.body)
        }
    }.getOrNull()

    /** A game's page (hold OK → Game details, an imd-tv idea): ESPN's summary, asked only now; null while scores are off or when it can't be had. */
    suspend fun details(game: Game): GameDetails? = withContext(Dispatchers.IO) {
        if (!settings.settings.first().sports.sportsScores || game.league == Leagues.CRICKET_INTL) return@withContext null
        runCatching {
            http.newCall(Request.Builder().url("${SportsEndpoints.espn}/${game.league}/summary?event=${game.id}").build()).execute().use { r ->
                check(r.isSuccessful) { "HTTP ${r.code}" }
                GameDetails.parse(r.body.string())
            }
        }.getOrNull()
    }

    /** Follows [side] of [game] in every competition of its family ([Leagues.family]), or stops; true when it is now followed. */
    suspend fun toggleFollow(game: Game, side: Side): Boolean = side.id?.let { toggleFollow(game.league, it, side.name) } ?: false

    /** Follows the team [teamId] of [league] (from Standings), or stops; true when it is now followed. */
    suspend fun toggleFollow(league: String, teamId: String, name: String): Boolean {
        val family = Leagues.family(league)
        var following = false
        settings.update { s ->
            val same = followed(s).filter { Leagues.family(it.league) == family && it.teamId == teamId }.mapTo(HashSet()) { it.stored }
            following = same.isEmpty()
            s.copy(sports = s.sports.copy(sportsTeams = if (following) s.sports.sportsTeams + FollowedTeam(league, teamId, name).stored else s.sports.sportsTeams - same))
        }
        return following
    }

    /** The best channel for the game [gameKey] ("league|id", a game's reminder) on today's board, the viewer's pick first. */
    suspend fun bestChannel(playlistId: Long?, gameKey: String): ChannelEntity? {
        val id = gameKey.substringAfter('|')
        val b = board(playlistId ?: return null, SportsDay.TODAY) ?: return null
        return (b.mine + b.leagues.flatMap { it.second }).firstOrNull { it.game.id == id }?.channels?.firstOrNull()?.channel
    }

    /**
     * Sports alerts while Tiviate is closed: the followed teams' games around now, from one scoreboard request per league
     * they play in (a second, the day before's, from 11:30 pm to 4 am in New York, so a late game's result isn't missed).
     * Null while scores are off or no team is followed, or when a request failed: the alerts then wait for the next look.
     */
    suspend fun followedNow(): List<Game>? = withContext(Dispatchers.IO) {
        val s = settings.settings.first()
        val follows = followed(s)
        if (!s.sports.sportsScores || follows.isEmpty()) return@withContext null
        val now = clock()
        val ids = follows.mapTo(HashSet()) { Leagues.family(it.league) to it.teamId }
        val games = ArrayList<Game>()
        for (league in followLeagues(follows)) for (date in EspnDays.covering(now - 4 * HOUR, now + 30 * MIN)) {
            games += runCatching { fetch("$league|$date", now) }.getOrElse { return@withContext null }
        }
        games.distinctBy { it.id }.filter { g -> listOfNotNull(g.home?.id, g.away?.id).any { (Leagues.family(g.league) to it) in ids } }
    }

    /** The player's "This game": the game [channel] shows now or within 15 minutes, on today's board; null while scores are off. */
    suspend fun gameOn(channel: ChannelEntity): BoardGame? {
        val b = board(channel.playlistId, SportsDay.TODAY) ?: return null
        val now = clock()
        // By key: the same channel in another playlist (Settings → Sports → Look for games in) has the same one.
        return (b.mine + b.leagues.flatMap { it.second }).firstOrNull { g ->
            (g.game.state == GameState.LIVE || (g.game.state == GameState.PRE && g.game.startMs - now <= 15 * MIN)) &&
                g.channels.any { it.channel.stableKey == channel.stableKey }
        }
    }

    /** Remembers [channel] for [game], or for its team [teamId] (Choose a channel's second choice). */
    suspend fun rememberPick(game: Game, teamId: String?, channel: ChannelEntity) {
        settings.update { it.copy(sports = it.sports.copy(sportsPicks = SportsPicks.remember(it.sports.sportsPicks, game, teamId, channel, clock()))) }
    }

    private suspend fun build(s: AppSettings, playlistId: Long?, day: SportsDay): SportsBoard {
        val now = clock()
        val tz = zone()
        val picked = orderedLeagues(s, country())
        val follows = followed(s)
        fun midnight(days: Int) = Calendar.getInstance(tz).run {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_MONTH, days)
            timeInMillis
        }
        val dayDates = EspnDays.covering(midnight(day.offset), midnight(day.offset + 1))
        val allDates = EspnDays.covering(midnight(-1), midnight(2)) // My teams: yesterday to tomorrow
        val followLeagues = followLeagues(follows)
        val failed = refresh((picked.flatMap { l -> dayDates.map { "${l.id}|$it" } } + followLeagues.flatMap { l -> allDates.map { "$l|$it" } }).distinct(), now)

        val local = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = tz }
        val days = SportsDay.entries.associateWith { local.format(Date(midnight(it.offset))) }
        // A game with no set time, or a tournament, is dated midnight in New York: its day is that date wherever the viewer is.
        fun dayOf(g: Game) = if (g.timeValid && !g.allDay) local.format(Date(g.startMs)) else EspnDays.covering(g.startMs, g.startMs + 1).first()
        fun on(g: Game, d: SportsDay) = dayOf(g) == days[d] || (d == SportsDay.TODAY && g.state == GameState.LIVE)
        // A Test or a race weekend comes back for every date it spans: once, as last told.
        fun games(league: String, dates: List<String>) =
            dates.mapNotNull { fetched["$league|$it"] }.sortedByDescending { it.atMs }.flatMap { it.games }.distinctBy { it.id }

        val followedIds = follows.mapTo(HashSet()) { Leagues.family(it.league) to it.teamId }
        fun followedIn(g: Game) = listOfNotNull(g.home?.id, g.away?.id).filterTo(LinkedHashSet()) { (Leagues.family(g.league) to it) in followedIds }
        val mine = if (follows.isEmpty()) emptyList() else (picked.map { it.id } + followLeagues).distinct()
            .flatMap { games(it, allDates) }.distinctBy { it.id }
            .filter { g -> followedIn(g).isNotEmpty() && SportsDay.entries.any { on(g, it) } }
            .sortedWith(ORDER)
        val rows = picked.mapNotNull { l -> games(l.id, dayDates).filter { on(it, day) }.sortedWith(ORDER).takeIf { it.isNotEmpty() }?.let { l to it } }
            .sortedBy { (_, games) -> games.none { it.state == GameState.LIVE } }

        val toMatch = (mine + rows.flatMap { it.second }).distinctBy { it.id }.filter { matchable(it, now) }
        val channels = playlistId?.let { match(it, toMatch, now, s) }.orEmpty()
        val withPicks = HashMap<String, List<GameChannel>>()
        if (playlistId != null) for (g in (mine + rows.flatMap { it.second }).distinctBy { it.id }) {
            if (g.state != GameState.POST) withPick(s, g, channels[g.id]?.channels.orEmpty())?.let { withPicks[g.id] = it }
        }
        fun card(g: Game): BoardGame {
            val found = channels[g.id]
            val list = withPicks[g.id] ?: found?.channels.orEmpty()
            return BoardGame(g, league(g), list, followedIn(g), local.parse(dayOf(g))!!.time + 12 * HOUR, found?.none?.takeIf { list.isEmpty() })
        }
        return SportsBoard(
            mine = mine.map(::card),
            leagues = rows.map { (l, games) -> l to games.map(::card) },
            failed = failed,
            seenProgrammes = channels.values.flatMap { it.channels }.filter { it.seen == Seen.SURE }.mapNotNullTo(HashSet()) { it.programme?.id },
        )
    }

    /** [list] with the viewer's pick for [g] first; null without a pick, or when its channel is no longer there. */
    private suspend fun withPick(s: AppSettings, g: Game, list: List<GameChannel>): List<GameChannel>? {
        val pick = SportsPicks.of(s.sports.sportsPicks, g) ?: return null
        val same = list.firstOrNull { it.channel.playlistId == pick.playlistId && it.channel.stableKey == pick.stableKey }
        val chosen = same ?: GameChannel(db.channels().byKey(pick.playlistId, pick.stableKey) ?: return null, Seen.MAYBE, null)
        return listOf(chosen.copy(why = Why.PICKED)) + list.filter { it.channel.id != chosen.channel.id }
    }

    /** Asks for the stale ones of [keys] ("league|yyyyMMdd"), 4 at a time. True when one of [keys] couldn't be updated. */
    private suspend fun refresh(keys: List<String>, now: Long): Boolean {
        val today = EspnDays.covering(now, now + 1).first()
        val stale = keys.filter { k -> fetched[k].let { it == null || now - it.atMs >= ttl(it, k.substringAfter('|'), today, now) } }
        for (batch in stale.chunked(4)) {
            val results = coroutineScope { batch.map { k -> async { k to runCatching { fetch(k, now) } } }.awaitAll() }
            for ((k, r) in results) fetched[k] = Fetched(now, r.getOrNull() ?: fetched[k]?.games.orEmpty(), r.isSuccess)
            // Unreachable (offline, blocked): the rest would each wait for their timeout too.
            if (results.any { it.second.exceptionOrNull() is IOException }) break
        }
        return keys.any { fetched[it]?.ok != true }
    }

    /**
     * A league's day is asked again after a minute when its last request failed or a game is on (or about to start),
     * after 6 hours once past, else after 15 minutes. A tournament on all week has nothing to update by the minute.
     */
    private fun ttl(f: Fetched, date: String, today: String, now: Long): Long = when {
        !f.ok -> MIN
        f.games.any { (it.state == GameState.LIVE && !it.allDay) || (it.state == GameState.PRE && it.timeValid && it.startMs - now <= 15 * MIN) } -> MIN
        date < today -> 6 * HOUR
        else -> 15 * MIN
    }

    private fun fetch(key: String, now: Long): List<Game> {
        val league = key.substringBefore('|')
        val date = key.substringAfter('|')
        val panel = league == Leagues.CRICKET_INTL
        // limit=1000 cuts a college football day to 25 games; 300 keeps them all.
        val url = if (panel) "${SportsEndpoints.cricket}?dates=$date"
            else "${SportsEndpoints.espn}/$league/scoreboard?dates=$date&limit=300${Leagues.byId(league)?.query.orEmpty()}"
        return http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            EspnJson.games(r.body.source(), league, now, if (panel) Leagues.CRICKET_CLASSES else null)
        }
    }

    /** The channels for each of [games] (by id): kept 10 minutes per game and state, while the playlist, guide and order stay the same. */
    private suspend fun match(playlistId: Long, games: List<Game>, now: Long, s: AppSettings): Map<String, Matched> {
        val version = guideVersion()
        val key = listOf(playlistId, version, s.sports.sportsBestQuality, s.sports.sportsCountries)
        if (matchedFor != key) {
            matched.clear()
            matchedFor = key
        }
        matched.values.removeAll { now - it.atMs >= 10 * MIN }
        val todo = games.filter { "${it.id}|${it.state}" !in matched }
        if (todo.isNotEmpty()) {
            val found = channelsFor(playlistId, todo, now, s)
            for (g in todo) matched["${g.id}|${g.state}"] = found[g.id] ?: Matched(now, emptyList(), null)
        }
        return games.associateWith { matched.getValue("${it.id}|${it.state}") }.mapKeys { it.key.id }
    }

    /**
     * The guide, providers' event channels and the feed's networks, merged: SHOWING IT first, then channels of the viewer's
     * countries ([AppSettings.sports.sportsCountries]), then ([AppSettings.sports.sportsBestQuality]) 4K before FHD, HD and SD. Copies of
     * one channel ("TSN 1 4K", "TSN 1 HD") count once for the first 12; the other copies follow them.
     */
    private suspend fun channelsFor(playlistId: Long, games: List<Game>, now: Long, s: AppSettings): Map<String, Matched> {
        val found = HashMap<String, MutableList<GameChannel>>()
        fun add(g: Game, c: ChannelEntity, seen: Seen, why: Why, p: ProgrammeEntity? = null, network: String? = null) {
            found.getOrPut(g.id) { ArrayList() } += GameChannel(c, seen, p, why, network)
        }

        val hits = guideHits(playlistId, games, now, hidden = false)
        val byRef = chunkedIn(hits.map { it.second.epgRef }.distinct()) { db.channels().byEpgRefs(playlistId, it) }.groupBy { it.epgRef }
        for ((g, p, seen) in hits) byRef[p.epgRef].orEmpty().forEach { add(g, it, seen, Why.GUIDE, p) }

        // Providers' event channels named after the game ("NFL 05: Saints @ Bengals"): live, or starting within 6 hours.
        for (g in games) {
            if (g.state != GameState.LIVE && g.startMs - now > 6 * HOUR) continue
            for (side in listOfNotNull(g.home, g.away)) {
                // A college team's shortest name is its mascot ("Bulldogs"), which other schools share: its own name instead.
                val pool = if (league(g).guesses) side.names else listOf(side.short)
                val fts = pool.filter { n -> n.count(Char::isLetter) >= 3 }.minByOrNull { it.length }?.let(ChannelRepository::ftsQuery) ?: continue
                db.channels().search(playlistId, fts, limit = 50).filter { GameMatcher.channelNamesGame(g, it.name) }.forEach { add(g, it, Seen.SURE, Why.NAMED) }
            }
        }

        // The feed's networks: their own channels are a guess, left out when their guide has another game then (CBS and FOX are regional).
        val byNetwork = HashMap<String, List<ChannelEntity>>()
        val noBroadcaster = HashSet<String>()
        for (g in games) {
            val wanted = g.networks.filter { GameMatcher.networkTerms(it).isNotEmpty() }
            var any = false
            for (network in wanted) {
                val candidates = byNetwork.getOrPut(network) {
                    val all = GameMatcher.networkTerms(network).mapNotNull(ChannelRepository::ftsQuery).distinct()
                        .flatMap { db.channels().searchShortest(playlistId, it) }.distinctBy { it.id }
                        .filter { GameMatcher.network(network, it.name, it.groupName) }
                    all.filterNot { Networks.westFeed(network, it.name) }.ifEmpty { all }
                }
                if (candidates.isEmpty()) continue
                any = true
                val at = if (g.state == GameState.LIVE) now else g.startMs + 20 * MIN
                val onAt = chunkedIn(candidates.mapNotNull { it.epgRef }.distinct()) { db.epg().programmesFor(it, at, at + 1) }.associateBy { it.epgRef }
                val why = if (network in g.teamNetworks) Why.TEAM else Why.NETWORK
                for (c in candidates) {
                    val p = c.epgRef?.let(onAt::get)
                    val another = p != null && (SportsDetector.isMatchup(p.title, sportsChannel = false) || p.subtitle?.let { SportsDetector.isMatchup(it, sportsChannel = false) } == true) &&
                        GameMatcher.programme(g, league(g), p.title, p.subtitle) == null
                    if (!another) add(g, c, Seen.MAYBE, why, network = network)
                }
            }
            if (wanted.isNotEmpty() && !any) noBroadcaster += g.id
        }

        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        val countries = s.sports.sportsCountries
        val lists = found.mapValues { (_, list) ->
            topCopies(
                list.sortedWith(
                    compareBy(
                        { it.seen != Seen.SURE }, { countries.isNotEmpty() && ChannelCountry.of(it.channel.name, it.channel.groupName) !in countries },
                        { if (s.sports.sportsBestQuality) -QualityTag.rank(it.channel.name) else 0 }, { it.channel.stableKey !in favorites }, { it.channel.sortIndex },
                    ),
                ).distinctBy { it.channel.id },
            )
        }
        // Nothing found: is it only on a channel the viewer hid?
        val empty = games.filter { lists[it.id].isNullOrEmpty() && it.state != GameState.POST }
        val hiddenOnly = if (empty.isEmpty()) emptySet() else guideHits(playlistId, empty, now, hidden = true).mapTo(HashSet()) { it.first.id }
        return games.associate { g ->
            val list = lists[g.id].orEmpty()
            val none = when {
                list.isNotEmpty() -> null
                g.id in hiddenOnly -> NoChannel.HIDDEN
                g.id in noBroadcaster -> NoChannel.NO_BROADCASTER
                else -> NoChannel.NO_GUIDE
            }
            g.id to Matched(now, list, none)
        }
    }

    /** The guide's programmes showing [games]: what is on now for live games; for later ones (a query per half-hour of kick-off) what starts around it. */
    private suspend fun guideHits(playlistId: Long, games: List<Game>, now: Long, hidden: Boolean): List<Triple<Game, ProgrammeEntity, Seen>> {
        val hits = ArrayList<Triple<Game, ProgrammeEntity, Seen>>()
        val (live, later) = games.partition { it.state == GameState.LIVE }
        for (group in listOf(live).filter { it.isNotEmpty() } + later.groupBy { it.startMs / (30 * MIN) }.values) {
            val onNow = group.first().state == GameState.LIVE
            val from = if (onNow) now - 12 * HOUR else group.minOf { it.startMs } - 120 * MIN
            val to = if (onNow) now else group.maxOf { it.startMs + league(it).lateMin * MIN }
            val until = if (onNow) now else group.minOf { it.startMs } + 20 * MIN
            val terms = group.flatMap { GameMatcher.terms(it, league(it)) }.distinct()
            // 400 terms (800 arguments) stay under SQLite's 999 on Fire OS 7.
            val rows = terms.chunked(400).flatMap { db.epg().programmesRaw(guide(playlistId, from, to, until, it, hidden)) }.distinctBy { it.id }
            for (p in rows) for (g in group) {
                val fits = onNow || (p.startMs in g.startMs - 120 * MIN..g.startMs + league(g).lateMin * MIN && p.stopMs > g.startMs + 20 * MIN)
                if (fits) GameMatcher.programme(g, league(g), p.title, p.subtitle)?.let { hits += Triple(g, p, it) }
            }
        }
        return hits
    }

    /**
     * Programmes on the playlist's visible channels ([hidden]: only on channels or groups the viewer hid) that start in
     * [[from], [to]], are still on at [until] and name one of [terms].
     */
    private fun guide(playlistId: Long, from: Long, to: Long, until: Long, terms: List<String>, hidden: Boolean = false) = SimpleSQLiteQuery(
        """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.startMs >= ? AND p.startMs <= ? AND p.stopMs > ?
             AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND ${if (hidden) HIDDEN else ChannelQuery.VISIBLE})
             AND (${terms.joinToString(" OR ") { "p.title LIKE ? OR p.subtitle LIKE ?" }})""",
        (listOf<Any>(from, to, until, playlistId) + terms.flatMap { listOf(it, it) }).toTypedArray(),
    )

    companion object {
        private const val SEP = "\u001F"
        /** Channels the viewer hid, or in groups they hid (a kids profile still sees only its own). */
        private const val HIDDEN = "(c.hidden = 1 OR c.groupName IN (SELECT gp.name FROM group_pref gp WHERE gp.playlistId = c.playlistId AND gp.hidden = 1)) AND " + ChannelQuery.KIDS_OK

        /** One of each channel's copies first (the best, as [list] is sorted), at most [first] of them, then the other copies. */
        internal fun topCopies(list: List<GameChannel>, first: Int = 12, copies: Int = 8): List<GameChannel> {
            val firsts = list.distinctBy { NameNormalizer.guideKey(it.channel.name) }.take(first)
            return firsts + (list - firsts.toSet()).take(copies)
        }
        private const val MIN = 60_000L
        private const val HOUR = 3_600_000L
        /** Live, then coming up, then finished; each by start. */
        private val ORDER = compareBy<Game>({ if (it.state == GameState.LIVE) 0 else if (it.state == GameState.PRE) 1 else 2 }, { it.startMs })

        fun followed(s: AppSettings): List<FollowedTeam> = s.sports.sportsTeams.mapNotNull { e ->
            e.split(SEP).takeIf { it.size == 3 }?.let { (league, id, name) -> FollowedTeam(league, id, name) }
        }.sortedBy { it.name }

        fun leagues(s: AppSettings, country: String): Set<String> = s.sports.sportsLeagues ?: Leagues.defaults(country)

        /** The leagues picked, in the viewer's order; those never put in order follow, as Settings lists them. */
        fun orderedLeagues(s: AppSettings, country: String): List<League> = leagues(s, country).let { ids ->
            Leagues.ALL.filter { it.id in ids }.sortedBy { s.sports.sportsLeagueOrder.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
        }

        private fun league(g: Game) = Leagues.byId(g.league)!!

        /** Races, fights, tournaments and the cricket panel have no table. */
        fun hasTable(league: String): Boolean = Leagues.byId(league)?.let { !it.event && it.id != Leagues.CRICKET_INTL } == true

        /** Live, or later within 48 hours (the Tomorrow tab reaches that far); never by a made-up time ("TBD"). */
        private fun matchable(g: Game, now: Long) = g.timeValid && (g.state == GameState.LIVE || (g.state == GameState.PRE && g.startMs - now <= 48 * HOUR))

        /**
         * A club is fetched in its league, its country's cups and Europe (ESPN keeps its id in all of them); another team in its league.
         * shortcut: a club followed from a European game is fetched in Europe (and the leagues picked) only, as its own league isn't
         * known; keep the club's home league with the follow if viewers miss its league games.
         */
        private fun followLeagues(follows: List<FollowedTeam>): List<String> = follows.flatMap { f ->
            val country = f.league.substringAfter('/').substringBefore('.')
            listOf(f.league) + if (Leagues.family(f.league) != "soccer") emptyList() else Leagues.ALL.map { it.id }.filter { id ->
                id.startsWith("soccer/uefa.") || (id.startsWith("soccer/$country.") && !id.last().isDigit())
            }
        }.distinct().filter { Leagues.byId(it) != null }
    }
}

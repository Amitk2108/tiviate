package app.tiviate.core.sports

import app.tiviate.core.meta.array
import app.tiviate.core.meta.obj
import app.tiviate.core.meta.reader
import app.tiviate.core.meta.string
import app.tiviate.core.xmltv.XmltvTime
import com.squareup.moshi.JsonReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import okio.Buffer
import okio.BufferedSource

enum class GameState { PRE, LIVE, POST }

/** A team, or a fighter (no [id]). [names] are the ways the feed writes it, for finding it in guides; [logo] is ESPN's picture of it. */
data class Side(val id: String?, val name: String, val short: String, val names: List<String>, val score: String?, val winner: Boolean, val logo: String? = null)

/**
 * A game, a race session, a fight card or a tennis tournament. [status] is the feed's own text once started ("34'",
 * "Final", a cricket summary), and "TBD" for a game with no set time ([timeValid] false: [startMs] then only gives its
 * day); otherwise the time before the start comes from [startMs]. [allDay] is for tennis tournaments.
 */
data class Game(
    val id: String,
    val league: String,
    val startMs: Long,
    val endMs: Long?,
    val allDay: Boolean,
    val state: GameState,
    val status: String?,
    val title: String,
    val home: Side?,
    val away: Side?,
    val networks: List<String>,
    val timeValid: Boolean = true,
    /** Those of [networks] that are a side's own (regional) channel, as the feed marks them ("home" or "away" market). */
    val teamNetworks: List<String> = emptyList(),
)

/** A team's season from ESPN's team schedule: its record ("18-12-8"), its place ("4th in Atlantic Division") and its games. */
data class TeamSeason(val record: String?, val standing: String?, val games: List<Game>)

/** ESPN's site API answers: a league's scoreboard (`events`) or the cricket score panel (`scores[].events`). */
object EspnJson {

    /**
     * The games of one answer for [league], their state as of [nowMs]. With [classes] (the cricket score panel) only
     * games of those classes with a Test-playing nation are kept. Anything wrong in the answer gives no games; an
     * IOException while reading [src] (a dropped connection) is thrown, so the caller can keep its last games.
     */
    fun games(src: BufferedSource, league: String, nowMs: Long, classes: Set<String>? = null): List<Game> {
        val body = Buffer().apply { writeAll(src) }
        return runCatching { read(body, league, nowMs, classes) }.getOrDefault(emptyList())
    }

    /** A team's schedule ("/teams/{id}/schedule"), its games as a scoreboard's; nothing on a broken answer. */
    fun season(src: BufferedSource, league: String, nowMs: Long): TeamSeason {
        val body = Buffer().apply { writeAll(src) }
        var record: String? = null
        var standing: String? = null
        val games = runCatching {
            read(body, league, nowMs, null) { r ->
                obj(r) { n ->
                    when (n) {
                        "recordSummary" -> record = string(r)
                        "standingSummary" -> standing = string(r)
                        else -> return@obj false
                    }
                    true
                }
            }
        }.getOrDefault(emptyList())
        return TeamSeason(record, standing, games)
    }

    private const val HOUR = 3_600_000L
    private val VERSUS = Regex("""\s+vs?\.?\s+""", RegexOption.IGNORE_CASE)
    private val NAME_WORD = Regex("""\p{L}{3,}""")

    private class Status(val state: String?, val text: String?, val summary: String?)

    private class Competition(
        val id: String?, val date: String?, val session: String?, val status: Status?, val timeValid: Boolean,
        val home: Side?, val away: Side?, val networks: List<String>, val classCard: String?, val teamNetworks: List<String>,
    )

    private class Event(val id: String?, val date: String?, val endDate: String?, val name: String?, val status: Status?, val competitions: List<Competition>)

    private fun read(src: BufferedSource, league: String, nowMs: Long, classes: Set<String>?, team: ((JsonReader) -> Unit)? = null): List<Game> {
        val r = reader(src)
        val out = ArrayList<Game>()
        obj(r) { name ->
            when (name) {
                "team" -> if (team != null) team(r) else return@obj false
                "events" -> array(r) { out += games(event(r), league, nowMs, classes) }
                "scores" -> array(r) { obj(r) { n -> if (n == "events") { array(r) { out += games(event(r), league, nowMs, classes) }; true } else false } }
                else -> return@obj false
            }
            true
        }
        return out
    }

    private val LOWER_TIERS = Regex("""\bITF\b|\b125\b|Challenger""", RegexOption.IGNORE_CASE)

    private fun games(e: Event, league: String, nowMs: Long, classes: Set<String>?): List<Game> {
        val name = e.name ?: return emptyList()
        if (league.startsWith("racing/")) {
            return e.competitions.mapNotNull { c ->
                game(c.id, league, c.date, null, c.status, c.timeValid, listOfNotNull(name, session(c.session)).joinToString(" · "), null, null, c.networks, emptyList(), nowMs)
            }
        }
        // The tours' feeds also list WTA 125, ITF and Challenger events, which TV guides don't show.
        if (league.startsWith("tennis/") && LOWER_TIERS.containsMatchIn(name)) return emptyList()
        val first = e.competitions.firstOrNull()
        if (classes != null && (first?.classCard !in classes || listOfNotNull(first?.home, first?.away).none { it.name in Leagues.CRICKET_NATIONS })) return emptyList()
        // A fight card's bouts each have a state; the card's is the event's. Tennis has no competitions.
        val card = league.startsWith("mma/")
        val (home, away) = if (card) fighters(name) else first?.home to first?.away
        val status = if (card || first == null) e.status else first.status
        val networks = e.competitions.flatMap { it.networks }.distinct()
        val teamNetworks = e.competitions.flatMap { it.teamNetworks }.distinct()
        return listOfNotNull(game(e.id, league, e.date, e.endDate, status, first?.timeValid ?: true, name, home, away, networks, teamNetworks, nowMs))
    }

    private fun game(
        id: String?, league: String, date: String?, endDate: String?, status: Status?, timeValid: Boolean,
        title: String, home: Side?, away: Side?, networks: List<String>, teamNetworks: List<String>, nowMs: Long,
    ): Game? {
        if (id == null) return null
        val start = time(date) ?: return null
        val end = time(endDate)
        val tennis = league.startsWith("tennis/")
        val state = when (status?.state) {
            "post" -> GameState.POST
            // The cricket panel says "in" before the start ("Starts at 14:30 local time").
            "in" -> if (start > nowMs) GameState.PRE else GameState.LIVE
            "pre" -> GameState.PRE
            // Upcoming tournaments have no status at all.
            else -> if (start > nowMs) GameState.PRE else if (end != null && end <= nowMs) GameState.POST else GameState.LIVE
        }
        val text = when {
            tennis -> null // the event's text can be one match's ("Retired")
            state == GameState.PRE -> status?.text?.takeIf { !timeValid }
            else -> status?.summary ?: status?.text
        }
        // Only tennis and golf tournaments: every cricket match "ends" at 23:59Z the next day.
        val allDay = (tennis || league.startsWith("golf/")) && end != null && end - start > 20 * HOUR
        return Game(id, league, start, end, allDay, state, text, title, home, away, networks, timeValid, teamNetworks)
    }

    private fun event(r: JsonReader): Event {
        var id: String? = null
        var date: String? = null
        var endDate: String? = null
        var name: String? = null
        var status: Status? = null
        val competitions = ArrayList<Competition>()
        obj(r) { n ->
            when (n) {
                "id" -> id = string(r)
                "date" -> date = string(r)
                "endDate" -> endDate = string(r)
                "name" -> name = string(r)
                "status" -> status = readStatus(r)
                "competitions" -> array(r) { competitions += competition(r) }
                else -> return@obj false
            }
            true
        }
        return Event(id, date, endDate, name, status, competitions)
    }

    private fun competition(r: JsonReader): Competition {
        var id: String? = null
        var date: String? = null
        var session: String? = null
        var status: Status? = null
        var timeValid = true
        var home: Side? = null
        var away: Side? = null
        var classCard: String? = null
        val networks = ArrayList<String>()
        val teamNetworks = ArrayList<String>()
        obj(r) { n ->
            when (n) {
                "id" -> id = string(r)
                "date" -> date = string(r)
                "timeValid" -> timeValid = string(r) != "false"
                "type" -> obj(r) { t -> if (t == "abbreviation") { session = string(r); true } else false }
                "class" -> obj(r) { c -> if (c == "generalClassCard") { classCard = string(r); true } else false }
                "status" -> status = readStatus(r)
                "competitors" -> array(r) {
                    competitor(r)?.let { (side, at) -> if (at == "home") home = side else if (at == "away") away = side }
                }
                "broadcasts" -> array(r) { broadcast(r, networks, teamNetworks) }
                else -> return@obj false
            }
            true
        }
        return Competition(id, date, session, status, timeValid, home, away, networks.distinct(), classCard, teamNetworks.distinct())
    }

    /**
     * A scoreboard's `{"market":"home","names":["MSG"]}`, or a team schedule's `{"market":{"type":"Home"},"media":{"shortName":"MSG"}}`.
     * A home or away market is a side's own channel.
     */
    private fun broadcast(r: JsonReader, into: MutableList<String>, teams: MutableList<String>) {
        var market: String? = null
        val names = ArrayList<String>()
        obj(r) { b ->
            when (b) {
                "names" -> strings(r, names)
                "market" -> market = if (r.peek() == JsonReader.Token.BEGIN_OBJECT) {
                    var type: String? = null
                    obj(r) { m -> if (m == "type") { type = string(r); true } else false }
                    type
                } else string(r)
                "media" -> obj(r) { m -> if (m == "shortName") { string(r)?.let(names::add); true } else false }
                else -> return@obj false
            }
            true
        }
        into += names
        if (market?.lowercase() == "home" || market?.lowercase() == "away") teams += names
    }

    /** A team and where it plays ("home" or "away"); null without a name. */
    private fun competitor(r: JsonReader): Pair<Side, String?>? {
        var at: String? = null
        var score: String? = null
        var winner = false
        var id: String? = null
        var display: String? = null
        var short: String? = null
        var nick: String? = null
        var logo: String? = null
        obj(r) { n ->
            when (n) {
                "homeAway" -> at = string(r)
                "winner" -> winner = string(r) == "true"
                "score" -> score = readScore(r)
                "team" -> obj(r) { t ->
                    when (t) {
                        "id" -> id = string(r)
                        "displayName" -> display = string(r)
                        "shortDisplayName" -> short = string(r)
                        "name" -> nick = string(r)
                        "logo" -> logo = string(r)
                        "logos" -> array(r) { obj(r) { l -> if (l == "href" && logo == null) { logo = string(r); true } else false } }
                        else -> return@obj false
                    }
                    true
                }
                else -> return@obj false
            }
            true
        }
        val name = display ?: short ?: nick ?: return null
        return Side(id, name, short ?: name, listOfNotNull(display, short, nick).distinct(), score, winner, logo?.takeIf { it.startsWith("https://") }) to at
    }

    /** A string, or an object's `displayValue`. */
    private fun readScore(r: JsonReader): String? {
        if (r.peek() != JsonReader.Token.BEGIN_OBJECT) return string(r)
        var value: String? = null
        obj(r) { n -> if (n == "displayValue") { value = string(r); true } else false }
        return value
    }

    private fun readStatus(r: JsonReader): Status {
        var state: String? = null
        var text: String? = null
        var summary: String? = null
        obj(r) { n ->
            when (n) {
                "summary" -> summary = string(r)
                "type" -> obj(r) { t ->
                    when (t) {
                        "state" -> state = string(r)
                        "shortDetail" -> text = string(r)
                        else -> return@obj false
                    }
                    true
                }
                else -> return@obj false
            }
            true
        }
        return Status(state, text, summary)
    }

    private fun strings(r: JsonReader, into: MutableList<String>) {
        if (r.peek() != JsonReader.Token.BEGIN_ARRAY) { r.skipValue(); return }
        r.beginArray()
        while (r.hasNext()) string(r)?.let(into::add)
        r.endArray()
    }

    /** A session's label: "FP1" as given, "Qual" as "Qualifying". The app shows labels through t(). */
    private fun session(abbreviation: String?) = if (abbreviation == "Qual") "Qualifying" else abbreviation

    /**
     * "UFC 335: Oliveira vs. Lopes": the last word of 3+ letters on each side of "vs". Cards list the away side first
     * (UFC isn't home-first), so the first-named fighter is the away side.
     */
    private fun fighters(card: String): Pair<Side?, Side?> {
        val sides = card.substringAfter(':').split(VERSUS)
        if (sides.size != 2) return null to null
        val (first, second) = sides.map { part -> NAME_WORD.findAll(part).lastOrNull()?.value?.let { Side(null, it, it, listOf(it), null, false) } }
        return second to first
    }

    // shortcut: reads ESPN's UTC times ("2026-11-29T16:30Z") and would ignore another offset; parse one if ESPN ever sends it.
    private fun time(iso: String?): Long? = iso?.let { XmltvTime.parse(it.filter(Char::isDigit).take(14)) }
}

/** ESPN's `dates=` days: US Eastern, as yyyyMMdd. */
object EspnDays {
    private val EASTERN = TimeZone.getTimeZone("America/New_York")
    private const val STEP_MS = 6 * 3_600_000L

    /** Every Eastern day that [fromMs, toMs) touches. Eastern days last 23 to 25 hours, so 6-hour steps miss none. */
    fun covering(fromMs: Long, toMs: Long): List<String> {
        if (toMs <= fromMs) return emptyList()
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = EASTERN }
        return ((fromMs until toMs step STEP_MS) + (toMs - 1)).map { day.format(Date(it)) }.distinct()
    }
}

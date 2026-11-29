package app.tiviate.core.match

import app.tiviate.core.sports.Game
import app.tiviate.core.sports.League
import app.tiviate.core.sports.Leagues
import app.tiviate.core.sports.Side
import java.text.Normalizer

/** SURE is shown as SHOWING IT; MAYBE is a guess. */
enum class Seen { SURE, MAYBE }

/**
 * Finds an ESPN game in the viewer's guide and channel names, offline and in whole words. SURE needs both sides
 * named, or for a race or tournament the series and the event; MAYBE is one side (or, for F1, UFC and tennis, the
 * series alone) with the league's name. Time windows are the caller's.
 */
object GameMatcher {

    /** How sure the programme [title] (with [subtitle]) is to show [game]; null when it doesn't. */
    fun programme(game: Game, league: League, title: String, subtitle: String?): Seen? {
        val text = fold("$title ${subtitle.orEmpty()}")
        if (elsewhere(text, game, league)) return null
        val leagueWord = words(league.words).foundIn(text)
        val home = game.home
        val away = game.away
        val sure: Boolean
        val oneSide: Boolean
        if (home != null && away != null) {
            val (h, a) = named(text, home, away, league)
            sure = h && a
            oneSide = h || a
        } else {
            sure = leagueWord && eventWords(game, league).foundIn(text)
            oneSide = false
        }
        return when {
            sure -> Seen.SURE
            league.guesses && leagueWord && (oneSide || league.event) -> Seen.MAYBE
            else -> null
        }
    }

    /** True when a channel's own name names both sides, as providers' event channels do ("NFL 05: Saints @ Bengals"). */
    fun channelNamesGame(game: Game, channelName: String): Boolean {
        val home = game.home ?: return false
        val away = game.away ?: return false
        val text = fold(channelName)
        val league = Leagues.byId(game.league)
        return !elsewhere(text, game, league) && named(text, home, away, league).let { (h, a) -> h && a }
    }

    /** True when [channelName] is [network]'s own channel: "FOX 5 New York" for FOX, but not "Fox News", "ESPN 2" or "CBS Sports Network". */
    fun network(network: String, channelName: String): Boolean {
        val channel = fold(NameNormalizer.normalize(channelName))
        return networkTerms(network).map(::fold).any { name ->
            val next = channel.removePrefix(name).substringBefore(' ')
            channel.startsWith(name) && (next.isEmpty() || (next !in SISTERS && (name.trim() in BROADCAST || next !in CABLE_SISTERS)))
        }
    }

    /** Channel names to look for when the feed lists [network]; none for streaming apps ("ESPN+", "Peacock", "NBA League Pass"). */
    fun networkTerms(network: String): List<String> {
        val folded = fold(network)
        if (network.trim().endsWith("+") || ".com" in network.lowercase() || STREAMING.foundIn(folded)) return emptyList()
        val names = SHORT_FORMS[folded.trim()] ?: listOf(NON_WORD.replace(network.lowercase(), " ").trim())
        // The channel search keeps "ESPN2" as one word and "ESPN 2" as two: look for both.
        return names.flatMap { listOf(it, fold(it).trim()) }.distinct()
    }

    /**
     * LIKE patterns, ready to bind ("%man%city%"), for the query that finds a game's candidate programmes: each side's
     * names with and without accents, plus the league's words where they alone can match (no sides, or F1, UFC, tennis).
     */
    fun terms(game: Game, league: League): List<String> {
        val sides = listOfNotNull(game.home, game.away)
        val texts = sides.flatMap { names(it, league) } + if (league.event || sides.size < 2) league.words else emptyList()
        val patterns = texts.flatMap { listOf(like(it.lowercase()), like(plain(it))) }.distinct()
        // "%afc%bournemouth%" finds nothing that "%bournemouth%" doesn't.
        return patterns.filter { p -> patterns.none { q -> q != p && q.trim('%') in p } }
    }

    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val MARKS = Regex("""\p{Mn}+""")

    private val REPLAY = words(
        "highlights", "replay", "classic", "classics", "rewind", "review", "recap", "best of", "magazine", "encore", "repeat",
        "re air", "condensed", "extended", "goals", "match of the day",
    )
    private val LIVE = words("live")
    private val YOUTH = words("women", "womens", "ladies", "reserves", "youth", "u18", "u19", "u20", "u21", "u23")
    /** Each sport's own name in guides: a programme naming only another sport is another game ("NCAA Basketball: Georgia at Kentucky"). */
    private val SPORT_NAMES = mapOf(
        "soccer" to words("football", "soccer", "futbol", "fussball", "calcio", "futebol", "voetbal"),
        "football" to words("football", "nfl", "ncaaf", "futbol americano"),
        "basketball" to words("basketball", "basket", "baloncesto", "nba", "ncaab", "euroleague"),
        "hockey" to words("hockey", "nhl"),
        "baseball" to words("baseball", "beisbol", "mlb"),
        "cricket" to words("cricket"),
        "rugby" to words("rugby"),
        "handball" to words("handball", "balonmano"),
    )
    /** Not part of an event's own name ("Etihad Airways Abu Dhabi Grand Prix" → etihad, dhabi). */
    private val GENERIC = setOf(
        "grand", "prix", "airways", "open", "final", "finals", "masters", "championship", "championships", "tour", "cup", "world",
        "series", "international", "presented", "fight", "night",
    )
    private val CLUB = setOf("fc", "afc", "cf", "sc", "ac", "as", "ssc", "cd", "ud", "vfb", "vfl", "fk", "sk")
    /** Guides' short forms of clubs the feed spells out. */
    private val ALIASES = mapOf(
        "manchester united" to listOf("man united", "man utd"),
        "tottenham hotspur" to listOf("tottenham"),
        "wolverhampton wanderers" to listOf("wolves"),
        "nottingham forest" to listOf("nottm forest"),
        "paris saint-germain" to listOf("paris sg", "psg"),
        "internazionale" to listOf("inter"),
        "borussia dortmund" to listOf("dortmund", "bvb"),
        "bayern munich" to listOf("bayern munchen"),
        "atletico madrid" to listOf("atleti"),
        "barcelona" to listOf("barca"),
        "west ham united" to listOf("west ham"),
        "leeds united" to listOf("leeds"),
        "newcastle united" to listOf("newcastle"),
        "sheffield united" to listOf("sheff utd"),
    ).mapKeys { fold(it.key) }

    /** ESPN's short network names, as channels are called. */
    private val SHORT_FORMS = mapOf(
        "usa net" to listOf("usa network"),
        "nhl net" to listOf("nhl network"),
        "nfl net" to listOf("nfl network"),
        "mlb net" to listOf("mlb network"),
        "fs1" to listOf("fox sports 1", "fs1"),
        "fs2" to listOf("fox sports 2", "fs2"),
        "cbssn" to listOf("cbs sports network"),
        "btn" to listOf("big ten network"),
        "accn" to listOf("acc network"),
        "secn" to listOf("sec network"),
        "tele" to listOf("telemundo"),
    ).mapKeys { fold(it.key).trim() }
    private val STREAMING = words(
        "app", "league pass", "season pass", "peacock", "apple tv", "prime video", "amazon", "dazn", "netflix", "max", "hulu",
        "youtube", "fubo", "sling", "ppv", "pay per view",
    )
    /** The word after a network's name that makes it a sister channel ("Fox News", "CBS Reality"). */
    private val SISTERS = setOf(
        "news", "business", "deportes", "sports", "sport", "kids", "life", "music", "movies", "film", "plus", "extra", "xtra",
        "reality", "crime", "brasil", "serie", "series", "tv", "weather", "classic",
    )
    /** "ESPN 2" is a sister, but "CBS 2 New York" is CBS's own local station. */
    private val CABLE_SISTERS = setOf("2", "3", "u")
    private val BROADCAST = setOf("abc", "cbs", "nbc", "fox", "cw", "the cw", "pbs", "telemundo", "univision", "unimas", "ion")

    /** A replay, another series or sport, or a women's or youth game when [game] isn't one. */
    private fun elsewhere(text: String, game: Game, league: League?): Boolean {
        if (REPLAY.foundIn(text) && !LIVE.foundIn(text)) return true
        if (league != null && words(league.notWords).foundIn(text)) return true
        if (league?.event != true && YOUTH.any { it in text && it !in own(game) }) return true
        val sport = SPORT_NAMES[game.league.substringBefore('/')] ?: return false
        return !sport.foundIn(text) && SPORT_NAMES.values.any { it.foundIn(text) }
    }

    private fun own(game: Game) =
        fold((listOf(game.title) + listOfNotNull(game.home, game.away).flatMap { names(it, Leagues.byId(game.league)) }).joinToString(" "))

    /** Which sides [text] names. Longer names go first and are blanked out, so "Michigan" isn't found inside "Michigan State". */
    private fun named(text: String, home: Side, away: Side, league: League?): Pair<Boolean, Boolean> {
        var rest = text
        var h = false
        var a = false
        val all = names(home, league).map { fold(it) to true } + names(away, league).map { fold(it) to false }
        for ((name, isHome) in all.sortedByDescending { it.first.length }) {
            if (name !in rest) continue
            rest = rest.replace(name, " ")
            if (isHome) h = true else a = true
        }
        return h to a
    }

    /**
     * A side's names of 3+ letters: the feed's, the same without club letters ("AFC Bournemouth" → "Bournemouth"), and
     * [ALIASES]. College teams leave out the bare mascot ("Bulldogs"): many schools share one.
     */
    private fun names(side: Side, league: League?): List<String> {
        val feed = (listOf(side.name, side.short) + if (league?.guesses == false) emptyList() else side.names).distinct()
        val bare = feed.map { name -> name.split(' ').dropWhile { fold(it).trim() in CLUB }.dropLastWhile { fold(it).trim() in CLUB }.joinToString(" ") }
        val all = (feed + bare).distinct()
        return (all + all.flatMap { ALIASES[fold(it)].orEmpty() }).filter { fold(it).count(Char::isLetter) >= 3 }.distinct()
    }

    /** The 4+-letter words of a race's or tournament's own name, without the session ("· Race"), generic words and the league's. */
    private fun eventWords(game: Game, league: League): List<String> {
        val leagueWords = league.words.flatMap { fold(it).trim().split(' ') }.toSet()
        return fold(game.title.substringBefore(" · ")).trim().split(' ')
            .filter { it.length >= 4 && it.all(Char::isLetter) && it !in GENERIC && it !in leagueWords }
            .map { " $it " }
    }

    private fun like(text: String) = "%" + NON_WORD.replace(text, "%").trim('%') + "%"

    private fun plain(text: String) = MARKS.replace(Normalizer.normalize(text.lowercase().replace("ß", "ss"), Normalizer.Form.NFD), "")

    private fun fold(text: String) = SportsDetector.fold(text)

    private fun words(vararg list: String) = list.map(::fold)

    private fun words(list: List<String>) = list.map(::fold)

    private fun List<String>.foundIn(text: String) = any { it in text }
}

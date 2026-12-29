package app.tiviate.data

import app.tiviate.core.match.EventChannels
import app.tiviate.core.match.SportsDetector
import app.tiviate.core.xmltv.XmltvProgramme
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.chunkedIn
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * A game (or other sport) in the guide and the channels showing it: favourites first, then list order, one per guide
 * channel; [sport] names its sport for Sports' chips (discussion #199), null when nothing says.
 */
data class SportsGame(val programme: ProgrammeEntity, val channels: List<ChannelEntity>, val sport: String? = null)

/**
 * Games on now and in the next 12 hours, each by start (a real matchup first among those starting together), and the
 * provider's event channels that carry a game in their name ([events], Reddit: flchamp89), in list order.
 */
data class SportsNow(val onNow: List<SportsGame>, val later: List<SportsGame>, val events: List<ChannelEntity> = emptyList())

/**
 * Sports from the viewer's own guide (no account, key or online service), on the playlist's visible channels.
 * Kept for five minutes, or until a guide refresh swaps in new programmes.
 */
internal class SportsFinder(private val db: TiviateDatabase, private val clock: () -> Long, private val guideVersion: suspend () -> Long) {

    private class Found(val playlistId: Long, val version: Long, val atMs: Long, val games: List<SportsGame>)

    @Volatile private var cache: Found? = null
    @Volatile private var lastEvents: Pair<Long, List<ChannelEntity>>? = null

    /**
     * What [find] found last for [playlistId], as of now, without reading the database: Sports shows it the moment it
     * opens (it was loaded in the background, [ChannelRepository.warmSportsAndRadar]), then [find] brings it up to date.
     */
    fun peek(playlistId: Long): SportsNow? {
        val c = cache?.takeIf { it.playlistId == playlistId && clock() - it.atMs < KEEP_MS } ?: return null
        val now = clock()
        return SportsNow(
            onNow = c.games.filter { it.programme.startMs <= now && it.programme.stopMs > now },
            later = c.games.filter { it.programme.startMs > now && it.programme.startMs < now + WINDOW_MS },
            events = lastEvents?.takeIf { it.first == playlistId }?.second.orEmpty(),
        )
    }

    // Callers are screens: the reading and sorting below would hold up the main thread on big lists.
    suspend fun find(playlistId: Long, on: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default): SportsNow = withContext(on) {
        val now = clock()
        val version = guideVersion()
        val games = cache?.takeIf { it.playlistId == playlistId && it.version == version && now - it.atMs < KEEP_MS }?.games
            ?: load(playlistId, now).also { cache = Found(playlistId, version, now, it) }
        SportsNow(
            onNow = games.filter { it.programme.startMs <= now && it.programme.stopMs > now },
            later = games.filter { it.programme.startMs > now && it.programme.startMs < now + WINDOW_MS },
            events = db.channels().eventCandidates(playlistId)
                .filter { EventChannels.isEventGroup(it.groupName) && EventChannels.isEvent(it.name) }.take(EVENTS)
                .also { lastEvents = playlistId to it },
        )
    }

    private suspend fun load(playlistId: Long, now: Long): List<SportsGame> {
        val from = now - WINDOW_MS
        val to = now + WINDOW_MS
        // Categories are told apart here: SQL can't fold accents ("Fútbol") or split a programme's several categories.
        val sportCategories = db.epg().categoriesBetween(playlistId, from, to, now).filter { SportsDetector.isSportCategory(it.split(SEP)) }
        // 900 categories and the query's 42 other arguments stay under SQLite's 999 (Fire OS 7).
        val rows = sportCategories.chunked(900).ifEmpty { listOf(emptyList()) }
            .flatMap { db.epg().programmesRaw(candidates(playlistId, it, from, to, now)) }
            .distinctBy { it.id }
        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        val order = compareBy<ChannelEntity>({ it.stableKey !in favorites }, { it.sortIndex })
        val byRef = chunkedIn(rows.map { it.epgRef }.distinct()) { db.channels().byEpgRefs(playlistId, it) }.groupBy { it.epgRef }
        // A title alone counts on sports channels only: each programme is read once, each channel's name once.
        val sportsChannel = HashMap<Long, Boolean>()
        val hits = rows.mapNotNull { p ->
            val verdict = SportsDetector.verdict(p.title, p.category?.split(SEP).orEmpty())
            if (verdict == SportsDetector.Verdict.NO) return@mapNotNull null
            byRef[p.epgRef].orEmpty()
                .filter { verdict == SportsDetector.Verdict.YES || sportsChannel.getOrPut(it.id) { SportsDetector.isSportsChannel(it.name, it.groupName) } }
                .sortedWith(order).takeIf { it.isNotEmpty() }?.let { p to it }
        }
        // The same game on several guide channels is one game; the best placed channel's programme stands for it.
        return hits.sortedWith(compareBy(order) { it.second.first() })
            .groupBy { (p, _) -> SportsDetector.gameKey(p.title) to p.startMs }.values
            .map { same ->
                val p = same.first().first
                SportsGame(p, same.flatMap { it.second }.sortedWith(order).distinctBy { it.epgRef }, SportsDetector.sportOf(p.title, p.category?.split(SEP).orEmpty()))
            }
            // By start; at the same start a real matchup ("A v B") comes before the rest.
            .map { it to SportsDetector.isMatchup(it.programme.title, sportsChannel = true) }
            .sortedWith(compareBy({ it.first.programme.startMs }, { !it.second }))
            .map { it.first }
    }

    /**
     * Step 2: what starts in [from, to) on the playlist's visible channels and runs past [now], with one of the sport
     * [categories], or with a title that may be a game or name a league on a channel that may be a sports one.
     * SportsDetector decides, channel by channel: these words only narrow the rows down.
     */
    private fun candidates(playlistId: Long, categories: List<String>, from: Long, to: Long, now: Long) = SimpleSQLiteQuery(
        """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.startMs >= ? AND p.startMs < ? AND p.stopMs > ?
             AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND ${ChannelQuery.VISIBLE})
             AND (p.category IN (${categories.joinToString { "?" }}) OR (
               p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND (${CHANNEL_LIKE.joinToString(" OR ") { "c.name LIKE ? OR c.groupName LIKE ?" }}))
               AND (${TITLE_LIKE.joinToString(" OR ") { "p.title LIKE ?" }})))
           ORDER BY p.startMs""",
        (listOf<Any>(from, to, now, playlistId) + categories + playlistId + CHANNEL_LIKE.flatMap { listOf("%$it%", "%$it%") } + TITLE_LIKE.map { "%$it%" })
            .toTypedArray(),
    )

    private companion object {
        const val WINDOW_MS = 12 * 3_600_000L
        // The games cover 12 hours either side and are sorted into on now and later at each look: a new guide starts over.
        const val KEEP_MS = 10 * 60_000L
        const val EVENTS = 100
        const val SEP = XmltvProgramme.CATEGORY_SEPARATOR
        /** In sports channels' names or groups ("Sky Sports", "ESPN2", "beIN", "Deportes"…): as SportsDetector's, or it never sees them (#205). */
        val CHANNEL_LIKE = listOf("sport", "espn", "bein", "dazn", "tsn", "deporte")
        /** In titles of games ("A v B", "A - B"…) or naming a league. */
        val TITLE_LIKE = listOf(
            " v ", " v. ", " vs ", " vs. ", " @ ", " at ", " x ", " - ", " – ", " / ",
            "nfl", "nba", "nhl", "mlb", "ufc", "f1", "formula 1", "motogp", "darts", "premier league", "laliga", "la liga",
            "serie a", "bundesliga", "ligue 1", "champions league", "ipl", "euroleague", "euroliga", "eurocup", "liga endesa", "acb",
        )
    }
}

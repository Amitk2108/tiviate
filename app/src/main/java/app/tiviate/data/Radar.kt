package app.tiviate.data

import app.tiviate.core.match.ProgrammeKind
import app.tiviate.core.match.ProgrammeKinds
import app.tiviate.core.xmltv.XmltvProgramme
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.chunkedIn
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Radar: programmes that started in the last half hour (newest first) and those starting in the next two hours. */
data class RadarNow(val started: List<ProgrammeHit>, val soon: List<ProgrammeHit>, private val kinds: Map<Long, Set<ProgrammeKind>> = emptyMap()) {
    /** Only [kind]'s programmes (null: all), at most [SHOWN] of each list: a kind changes at once, without asking the database again. */
    fun of(kind: ProgrammeKind?): RadarNow {
        fun keep(list: List<ProgrammeHit>) = list.filter { kind == null || kind in kinds[it.programme.id].orEmpty() }.take(SHOWN)
        return RadarNow(keep(started), keep(soon), kinds)
    }

    /** How many programmes [of] shows for [kind]. */
    fun count(kind: ProgrammeKind?): Int = of(kind).let { it.started.size + it.soon.size }

    private companion object { const val SHOWN = 60 }
}

/**
 * GitHub #77 (selivanoff2009, an OTT Navigator idea): across the playlist's visible channels, from the viewer's own guide.
 * One channel per guide channel (favourites first, then list order).
 */
internal class RadarFinder(private val db: TiviateDatabase, private val clock: () -> Long, private val guideVersion: suspend () -> Long = { 0L }) {

    private class Found(val playlistId: Long, val version: Long, val atMs: Long, val hits: List<ProgrammeHit>, val kinds: Map<Long, Set<ProgrammeKind>>)

    /** The programmes of the last look, over a window [KEEP_MS] wider: a look within [KEEP_MS] sorts them again (a user found Radar always loading). */
    @Volatile private var cache: Found? = null

    suspend fun find(playlistId: Long, kind: ProgrammeKind?): RadarNow = find(playlistId).of(kind)

    /** What the last look found, as of now, without the database (null when there is none or it is too old). */
    fun peek(playlistId: Long): RadarNow? = cache?.takeIf { it.playlistId == playlistId && clock() - it.atMs < KEEP_MS }?.let { at(it, clock()) }

    /** Every kind, each programme's kinds kept for [RadarNow.of]. */
    suspend fun find(playlistId: Long, on: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default): RadarNow = withContext(on) {
        val now = clock()
        val version = guideVersion()
        cache?.takeIf { it.playlistId == playlistId && it.version == version && now - it.atMs < KEEP_MS }?.let { return@withContext at(it, now) }
        val rows = db.epg().programmesRaw(
            SimpleSQLiteQuery(
                """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
                   WHERE p.startMs >= ? AND p.startMs < ? AND p.stopMs > ?
                     AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND ${ChannelQuery.VISIBLE})
                   ORDER BY p.startMs LIMIT $ROWS""",
                arrayOf<Any>(now - STARTED_MS, now + SOON_MS + KEEP_MS, now, playlistId),
            ),
        )
        val kinds = rows.associate { it.id to ProgrammeKinds.of(it.category?.split(XmltvProgramme.CATEGORY_SEPARATOR).orEmpty(), it.episode != null) }
        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        val order = compareBy<ChannelEntity>({ it.stableKey !in favorites }, { it.sortIndex })
        val byRef = chunkedIn(rows.map { it.epgRef }.distinct()) { db.channels().byEpgRefs(playlistId, it) }.groupBy { it.epgRef }
        val hits = rows.mapNotNull { p -> byRef[p.epgRef]?.minWithOrNull(order)?.let { ProgrammeHit(p, it) } }
            .distinctBy { it.programme.epgRef to it.programme.startMs } // one guide listed twice
        val found = Found(playlistId, version, now, hits, kinds)
        cache = found
        at(found, now)
    }

    private fun at(f: Found, now: Long) = RadarNow(
        started = f.hits.filter { it.programme.startMs <= now && it.programme.startMs >= now - STARTED_MS && it.programme.stopMs > now }
            .sortedByDescending { it.programme.startMs },
        soon = f.hits.filter { it.programme.startMs > now && it.programme.startMs < now + SOON_MS },
        kinds = f.kinds,
    )

    private companion object {
        const val STARTED_MS = 30 * 60_000L
        const val SOON_MS = 2 * 3_600_000L
        const val ROWS = 4000
        const val KEEP_MS = 5 * 60_000L
    }
}

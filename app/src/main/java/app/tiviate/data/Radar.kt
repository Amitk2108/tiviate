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
data class RadarNow(val started: List<ProgrammeHit>, val soon: List<ProgrammeHit>)

/**
 * GitHub #77 (selivanoff2009, an OTT Navigator idea): across the playlist's visible channels, from the viewer's own guide.
 * One channel per guide channel (favourites first, then list order).
 */
internal class RadarFinder(private val db: TiviateDatabase, private val clock: () -> Long) {

    suspend fun find(playlistId: Long, kind: ProgrammeKind?): RadarNow = withContext(Dispatchers.Default) {
        val now = clock()
        val rows = db.epg().programmesRaw(
            SimpleSQLiteQuery(
                """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
                   WHERE p.startMs >= ? AND p.startMs < ? AND p.stopMs > ?
                     AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND ${ChannelQuery.VISIBLE})
                   ORDER BY p.startMs LIMIT $ROWS""",
                arrayOf<Any>(now - STARTED_MS, now + SOON_MS, now, playlistId),
            ),
        ).filter { kind == null || kind in ProgrammeKinds.of(it.category?.split(XmltvProgramme.CATEGORY_SEPARATOR).orEmpty(), it.episode != null) }
        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        val order = compareBy<ChannelEntity>({ it.stableKey !in favorites }, { it.sortIndex })
        val byRef = chunkedIn(rows.map { it.epgRef }.distinct()) { db.channels().byEpgRefs(playlistId, it) }.groupBy { it.epgRef }
        val hits = rows.mapNotNull { p -> byRef[p.epgRef]?.minWithOrNull(order)?.let { ProgrammeHit(p, it) } }
            .distinctBy { it.programme.epgRef to it.programme.startMs } // one guide listed twice
        RadarNow(
            started = hits.filter { it.programme.startMs <= now }.sortedByDescending { it.programme.startMs }.take(SHOWN),
            soon = hits.filter { it.programme.startMs > now }.take(SHOWN),
        )
    }

    private companion object {
        const val STARTED_MS = 30 * 60_000L
        const val SOON_MS = 2 * 3_600_000L
        const val ROWS = 4000
        const val SHOWN = 60
    }
}

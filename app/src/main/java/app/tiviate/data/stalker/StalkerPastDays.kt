package app.tiviate.data.stalker

import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.sync.EpgSyncer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections

/**
 * GitHub #142 (beliakof-maker): a Stalker portal's guide for all its channels (get_epg_info) brings little of the past,
 * so a week-long archive showed about a day. The days before come from the portal's guide for that one channel
 * (get_simple_data_table, as a MAG box's archive menu reads it) when its programme list opens, once per guide update.
 */
class StalkerPastDays(private val db: TiviateDatabase, private val portal: () -> StalkerPortal) {

    private val done = Collections.synchronizedSet(HashSet<String>())

    /** Adds what the portal has for [channel] over the last [days] days and the guide lacks; true when it added any. */
    suspend fun fill(channel: ChannelEntity, days: Int, now: Long = System.currentTimeMillis()): Boolean = withContext(Dispatchers.IO) {
        val ref = channel.epgRef ?: return@withContext false
        if (days < 1 || (channel.catchupDays ?: 0) < 1) return@withContext false
        val p = db.playlists().get(channel.playlistId) ?: return@withContext false
        val url = p.url
        val mac = p.xtreamUser
        if (p.type != PlaylistType.STALKER || url == null || mac == null) return@withContext false
        // Only a channel on the portal's own guide: another guide brings its own past.
        val source = db.epg().autoSource(p.id)?.takeIf { it.url.startsWith(EpgSyncer.PORTAL_GUIDE) } ?: return@withContext false
        if (!ref.startsWith("${source.id}:")) return@withContext false
        if (!done.add("${channel.playlistId}:${channel.stableKey}:${source.activeGeneration}")) return@withContext false
        val portalId = channel.stableKey.removePrefix("k:")
        val from = now - minOf(days, MAX_DAYS) * DAY
        val have = db.epg().programmesFor(listOf(ref), from, now + DAY)
        val found = (0..minOf(days, MAX_DAYS)).flatMap { d ->
            portal().dayGuide(url, mac, portalId, portal().dayOf(now - d * DAY), p.userAgent, p.xtreamPass)
        }
        val add = found.asSequence()
            .filter { !it.title.isNullOrBlank() && it.stopSec > it.startSec && it.stopSec * 1000 > from && it.startSec * 1000 < now }
            .distinctBy { it.startSec }
            // What the guide already has stays as it is: nothing that overlaps it comes in twice.
            .filter { new -> have.none { it.startMs < new.stopSec * 1000 && new.startSec * 1000 < it.stopMs } }
            .map {
                ProgrammeEntity(
                    sourceId = source.id, epgRef = ref, startMs = it.startSec * 1000, stopMs = it.stopSec * 1000,
                    title = it.title!!, description = it.description, generation = source.activeGeneration,
                )
            }.toList()
        if (add.isNotEmpty()) db.epg().insertProgrammes(add)
        app.tiviate.data.EventLog.note("Stalker", "archive days: ${add.size} programmes added for channel $portalId")
        add.isNotEmpty()
    }

    private companion object {
        const val DAY = 86_400_000L
        /** A week is what portals keep; more would ask the portal for many pages each time a list opens. */
        const val MAX_DAYS = 7
    }
}

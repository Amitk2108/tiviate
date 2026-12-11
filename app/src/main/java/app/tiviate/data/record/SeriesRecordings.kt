package app.tiviate.data.record

import android.content.Context
import app.tiviate.TiviateApp
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import kotlin.math.abs

/**
 * Record series: every airing of a show on one channel, as the guide lists it, or with [Rule.skipRepeats]
 * the episodes not recorded before (by the guide's episode number or episode title). Rules live in
 * [app.tiviate.data.AppSettings.seriesRecordings]; [bookDue] books what the next two days bring, as single recordings.
 */
object SeriesRecordings {

    data class Rule(val playlistId: Long, val stableKey: String, val title: String, val skipRepeats: Boolean) {
        val stored: String get() = listOf(playlistId.toString(), stableKey, title, if (skipRepeats) "1" else "0").joinToString(US)

        companion object {
            fun parse(s: String): Rule? = s.split(US).takeIf { it.size == 4 }?.let { (p, k, t, skip) -> p.toLongOrNull()?.let { Rule(it, k, t, skip == "1") } }
        }
    }

    private const val US = "\u001F"
    private const val AHEAD_MS = 2 * 24 * 3_600_000L

    /** How an airing is named in Recordings: the show, then its episode when the guide gives one. */
    fun named(p: ProgrammeEntity): String = listOfNotNull(p.title, (p.episode ?: p.subtitle)?.takeIf { it.isNotBlank() }).joinToString(" · ")

    private fun episodeOf(p: ProgrammeEntity) = (p.episode ?: p.subtitle)?.takeIf { it.isNotBlank() }

    /** The airings of [rule] among [programmes] to book now: still to come, not booked at that time (a cancelled one stays cancelled), and with skip-repeats, an episode not recorded before. */
    fun toBook(rule: Rule, programmes: List<ProgrammeEntity>, existing: List<RecordingEntity>, now: Long): List<ProgrammeEntity> {
        val kept = existing.filter { it.status != RecordingStatus.CANCELLED && it.status != RecordingStatus.FAILED }.mapTo(HashSet()) { it.title }
        val picked = ArrayList<ProgrammeEntity>()
        for (p in programmes.sortedBy { it.startMs }) {
            if (!p.title.equals(rule.title, ignoreCase = true) || p.startMs <= now) continue
            if (existing.any { abs(it.startMs - p.startMs) < 60_000 }) continue
            if (rule.skipRepeats && episodeOf(p) != null && (named(p) in kept || picked.any { named(it) == named(p) })) continue
            picked += p
        }
        return picked
    }

    /** Books every rule's coming airings (Tiviate opening, every hour while open, and when a rule is added). */
    suspend fun bookDue(context: Context, now: Long = System.currentTimeMillis()) {
        val graph = (context.applicationContext as TiviateApp).graph
        val s = graph.settings.latest
        if (!s.recordingAllowed) return
        for (rule in s.seriesRecordings.mapNotNull(Rule::parse)) {
            val channel = graph.db.channels().byKey(rule.playlistId, rule.stableKey) ?: continue
            val ref = channel.epgRef ?: continue
            val programmes = graph.db.epg().programmesFor(listOf(ref), now, now + AHEAD_MS)
            val existing = graph.db.recordings().forChannel(rule.playlistId, rule.stableKey)
            for (p in toBook(rule, programmes, existing, now)) Recordings.schedule(context, channel, named(p), p.startMs, p.stopMs + Recordings.lateMs(s))
        }
    }
}

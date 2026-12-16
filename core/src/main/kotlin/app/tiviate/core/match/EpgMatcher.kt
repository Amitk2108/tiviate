package app.tiviate.core.match

import app.tiviate.core.xmltv.XmltvChannel

data class EpgRef(val sourceId: Long, val xmltvId: String) {
    /** Compact form stored on channels and programmes: "sourceId:xmltvId". */
    fun encode(): String = "$sourceId:$xmltvId"
}

/**
 * Matches playlist channels to XMLTV channels: exact `tvg-id` first (case-insensitive), then the
 * normalized display name. When several sources know a channel, the lowest priority number wins;
 * on equal priority the first one added wins. [loose] ("Match guides more loosely", an imd-tv idea): "&" is "and",
 * and a long name one letter away matches when it is the only one so close (never when a number differs).
 * [idOnly] ("Match guides by channel id only", GitHub discussion #19): only the `tvg-id`, never a name.
 */
class EpgMatcher(private val loose: Boolean = false, private val idOnly: Boolean = false) {

    private class Candidate(val priority: Int, val ref: EpgRef)

    private val byId = HashMap<String, Candidate>()
    /** GitHub #114: ids without a feed ("arte.de" for iptv-org's "arte.de@SD"), when the exact id isn't there. */
    private val byBase = HashMap<String, Candidate>()
    private val byName = HashMap<String, Candidate>()
    /** Loose: each long name with one letter left out, to the names it came from. */
    private val byDeletion = HashMap<String, MutableSet<String>>()

    fun add(sourceId: Long, priority: Int, channel: XmltvChannel) {
        val candidate = Candidate(priority, EpgRef(sourceId, channel.id))
        val id = channel.id.lowercase()
        offer(byId, id, candidate)
        feedless(id)?.let { offer(byBase, it, candidate) }
        for (name in channel.displayNames) {
            for (key in keys(name)) {
                offer(byName, key, candidate)
                if (loose && key.length >= MIN_CLOSE) deletions(key).forEach { byDeletion.getOrPut(it) { HashSet() } += key }
            }
        }
    }

    fun match(tvgId: String?, names: List<String>): EpgRef? {
        if (!tvgId.isNullOrBlank()) {
            val id = tvgId.trim().lowercase()
            val base = feedless(id) ?: id
            (byId[id] ?: byId[base] ?: byBase[base])?.let { return it.ref }
        }
        if (idOnly) return null
        for (name in names) for (key in keys(name)) byName[key]?.let { return it.ref }
        if (loose) for (name in names) close(NameNormalizer.guideKey(name))?.let { return it }
        return null
    }

    private fun keys(name: String): List<String> =
        listOfNotNull(NameNormalizer.guideKey(name), if (loose && '&' in name) NameNormalizer.guideKey(name.replace("&", " and ")) else null)
            .filter { it.isNotEmpty() }.distinct()

    /** The one guide channel whose name is one letter away from [key] (same numbers), or null. */
    private fun close(key: String): EpgRef? {
        if (key.length < MIN_CLOSE) return null
        val near = HashSet<String>()
        (deletions(key) + key).forEach { v -> byDeletion[v]?.let(near::addAll) }
        val digits = key.filter(Char::isDigit)
        return near.filter { it != key && it.filter(Char::isDigit) == digits && oneApart(it, key) }
            .mapNotNull { byName[it]?.ref }.distinct().singleOrNull()
    }

    private fun deletions(key: String): List<String> = key.indices.map { key.removeRange(it, it + 1) }

    /** One letter changed, added or left out. */
    private fun oneApart(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < minOf(a.length, b.length) && a[i] == b[i]) i++
        return when {
            a.length == b.length -> a.substring(i + 1) == b.substring(i + 1)
            a.length > b.length -> a.substring(i + 1) == b.substring(i)
            else -> a.substring(i) == b.substring(i + 1)
        }
    }

    companion object {
        /** Shorter names are too alike ("Kino", "Kina"). */
        private const val MIN_CLOSE = 8

        /** [id] without iptv-org's feed ("arte.de@SD" → "arte.de"), or null when it has none. */
        fun feedless(id: String): String? = id.substringBefore('@').takeIf { it.isNotEmpty() && it.length < id.length }
    }

    private fun offer(map: HashMap<String, Candidate>, key: String, candidate: Candidate) {
        val existing = map[key]
        if (existing == null || candidate.priority < existing.priority) map[key] = candidate
    }
}

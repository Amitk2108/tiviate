package app.tiviate.core.match

/** Is a channel in another playlist the same channel? Ids first, then names that normalise to the same words. */
object ChannelMatch {

    data class Ids(val tvgId: String?, val guideId: String?, val name: String)

    private val PLACEHOLDERS = setOf("none", "null", "nil", "unknown", "n/a", "na", "tbd", "noepg", "no-epg")

    /** Trimmed, lowercased id worth comparing; null for blanks, ids without a letter ("1346") and placeholders. */
    fun usable(id: String?): String? = id?.trim()?.lowercase()?.takeIf { v -> v.any(Char::isLetter) && v !in PLACEHOLDERS }

    /** Same [NameNormalizer.normalize] result, not empty. */
    fun sameName(a: String, b: String): Boolean = NameNormalizer.normalize(a).let { it.isNotEmpty() && it == NameNormalizer.normalize(b) }

    /** 0 same tvg-id, 1 same guide channel, 2 same name; null = not the same channel. */
    fun rank(a: Ids, b: Ids): Int? {
        val aTvg = usable(a.tvgId)
        if (aTvg != null && aTvg == usable(b.tvgId)) return 0
        val bIds = setOfNotNull(usable(b.tvgId), usable(b.guideId))
        if (listOfNotNull(aTvg, usable(a.guideId)).any { it in bIds }) return 1
        if (!sameName(a.name, b.name)) return null
        val (ca, cb) = NameNormalizer.country(a.name) to NameNormalizer.country(b.name)
        return if (ca != null && cb != null && ca != cb) null else 2
    }
}

package app.tiviate.core.m3u

/**
 * A film or an episode in an M3U list. [inPanel]: an Xtream panel's own film or series link, which is never a channel; any
 * other is a film file, which some lists have as a channel. [series] is set for an episode; [title] is "" when the list gives none.
 */
data class M3uTitle(val id: Long, val inPanel: Boolean, val series: String? = null, val season: Int = 1, val episode: Int = 1, val title: String = "") {
    val seriesId: Long? get() = series?.let { M3uTitles.idOf("series " + it.lowercase()) }
}

object M3uTitles {
    private val PANEL = Regex("""^[a-z]+://([^/]+)/(movie|series)/[^/]+/[^/]+/(\d{1,15})\.\w+$""", RegexOption.IGNORE_CASE)
    private val FILM_FILES = setOf("mkv", "mp4", "avi", "m4v", "mov", "wmv", "mpg", "mpeg", "divx", "webm")
    /** "Name S01E02 Title", "Name T1 EP2" (Spanish), "Name 1x02 - Title". */
    private val EPISODE = Regex("""(?<![A-Za-z0-9])(?:[ST](\d{1,3})[\s._-]*EP?[\s._-]*(\d{1,4})|(\d{1,2})x(\d{2,3}))(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)
    private val BEFORE = charArrayOf(' ', '.', '_', '-', '–', '|', ':', '(', '[')
    private val AFTER = charArrayOf(' ', '.', '_', '-', '–', '|', ':', ')', ']')

    /** Null: a channel. [ownPanel]: the list is the panel's, whose film and episode numbers are then the ids (as from its API). */
    fun of(name: String, url: String, ownPanel: Boolean = false): M3uTitle? {
        val path = url.substringBefore('?').substringBefore('#')
        val panel = if (path.contains("/movie/", true) || path.contains("/series/", true)) PANEL.find(path) else null
        if (panel == null && path.substringAfterLast('/').substringAfterLast('.', "").lowercase() !in FILM_FILES) return null
        val (host, kind, number) = panel?.destructured?.toList() ?: listOf("", "", "")
        // A panel's link has the login in it: without it, so a new password keeps where the viewer stopped.
        val id = if (panel == null) idOf(path) else if (ownPanel) number.toLong() else idOf("$host $kind $number".lowercase())
        val at = if (kind.equals("movie", true)) null else EPISODE.find(name)
        if (at == null) return M3uTitle(id, panel != null, series = name.takeIf { kind.equals("series", true) })
        val (s, e, s2, e2) = at.destructured
        val show = name.substring(0, at.range.first).trimEnd(*BEFORE).trimStart()
        return M3uTitle(id, panel != null, show.ifEmpty { name }, (s + s2).toInt(), (e + e2).toInt(), name.substring(at.range.last + 1).trimStart(*AFTER).trimEnd())
    }

    /** The same number for the same text at every update (FNV-1a), in the 52 bits every JSON reader keeps. */
    internal fun idOf(text: String): Long {
        var h = -3750763034362895579L
        for (c in text) h = (h xor c.code.toLong()) * 1099511628211L
        return h and 0xFFFFFFFFFFFFFL
    }
}

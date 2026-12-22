package app.tiviate.core.match

/**
 * The names editor: removes the provider's prefixes ("UK:", "IN |") and suffixes ("| FHD", "HEVC")
 * from channel names, case-insensitively. Lists are typed comma-separated.
 */
object NameEditor {

    fun parse(list: String?): List<String> =
        list.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.sortedByDescending { it.length }

    /** [plain]: "Tidier channel names" (Settings) first makes styled letters plain ([plain]). */
    fun clean(name: String, prefixes: List<String>, suffixes: List<String>, plain: Boolean = false): String {
        // Report 314 ("it doesn't let you apply"): with tidier names on, the name lost its "|" before "| FHD" was looked
        // for. The prefixes and suffixes go first, as the viewer typed them, and again once the name is tidied.
        if (plain) return strip(plain(strip(name, prefixes, suffixes)), prefixes.map(::plain), suffixes.map(::plain))
        return strip(name, prefixes, suffixes)
    }

    private fun strip(name: String, prefixes: List<String>, suffixes: List<String>): String {
        if (prefixes.isEmpty() && suffixes.isEmpty()) return name
        var out = name.trim()
        prefixes.firstNotNullOfOrNull { pattern(it, start = true)?.find(out) }?.let { out = out.substring(it.range.last + 1).trimStart() }
        suffixes.firstNotNullOfOrNull { pattern(it, start = false)?.find(out) }?.let { out = out.substring(0, it.range.first).trimEnd() }
        return out.ifEmpty { name.trim() } // never leave a channel without a name
    }

    /** [text] at the start (or end) of a name, whatever the spaces around its letters and signs ("UK:" finds "UK :"). */
    private fun pattern(text: String, start: Boolean): Regex? = patterns.getOrPut(text to start) { compile(text, start) ?: NONE }.takeIf { it !== NONE }

    // Compiled once per prefix: the names editor runs over every channel of a playlist (100,000 on some).
    private val patterns = java.util.concurrent.ConcurrentHashMap<Pair<String, Boolean>, Regex>()
    private val NONE = Regex("$^")

    private fun compile(text: String, start: Boolean): Regex? {
        val chars = text.filterNot(Char::isWhitespace).ifEmpty { return null }
        val body = chars.map { Regex.escape(it.toString()) }.joinToString("\\s*")
        return Regex(if (start) "^$body" else "$body$", RegexOption.IGNORE_CASE)
    }

    // Symbols ("◉", "★", emoji) and the emoji variation selector.
    private val SYMBOLS = Regex("""[\p{So}\x{FE0F}]""")
    private val SPACES = Regex("""\s+""")
    private const val DECOR = "#=*~_|•●◉★☆▬═━─-"

    /** Tidier channel names (an imd-tv idea, 0.7.4): styled letters ("ⓋⒾⓅ", "ᴿᴬᵂ", "ＨＢＯ") made plain, symbols dropped. */
    fun plain(name: String): String =
        SPACES.replace(SYMBOLS.replace(java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC), " "), " ").trim().ifEmpty { name.trim() }

    /** A row that only separates the list ("##### UK SPORTS #####", "------"), not a channel. */
    fun isSeparator(name: String): Boolean {
        val t = name.trim()
        if (t.none(Char::isLetterOrDigit)) return t.length >= 3
        val lead = t.takeWhile { it in DECOR || it == ' ' }.count { it in DECOR }
        val trail = t.takeLastWhile { it in DECOR || it == ' ' }.count { it in DECOR }
        return lead >= 2 && trail >= 2
    }
}

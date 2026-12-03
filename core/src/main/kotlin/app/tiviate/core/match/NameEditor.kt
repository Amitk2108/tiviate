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
        if (plain) return clean(plain(name), prefixes, suffixes)
        if (prefixes.isEmpty() && suffixes.isEmpty()) return name
        var out = name.trim()
        prefixes.firstOrNull { out.startsWith(it, ignoreCase = true) }?.let { out = out.substring(it.length).trimStart() }
        suffixes.firstOrNull { out.endsWith(it, ignoreCase = true) }?.let { out = out.substring(0, out.length - it.length).trimEnd() }
        return out.ifEmpty { name.trim() } // never leave a channel without a name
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

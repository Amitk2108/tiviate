package app.tiviate.core.match

import java.text.Normalizer

/** Reduces channel names to a comparable form: "UK | BBC One FHD" → "bbc one". */
object NameNormalizer {

    private val COUNTRY_PREFIX = Regex("""^\s*[A-Za-z]{2,3}\s*(?:[:|]\s*|\s-\s+)""")
    private val MARKS = Regex("""\p{Mn}+""")
    private val NON_ALNUM = Regex("""[^\p{L}\p{N}]+""")
    private val NON_LATIN_ALNUM = Regex("""[^a-z0-9]+""")
    private val QUALITY = Regex(
        """\b(?:hd|fhd|uhd|sd|hq|lq|4k|8k|hevc|h264|h265|x264|x265|hdr|hdr10|\d{2,3}fps|\d{3,4}[pi])\b""",
    )
    private val SPACES = Regex("""\s+""")

    /** Letters of every alphabet count ("НТВ HD" → "нтв"). */
    fun normalize(name: String): String = normalize(name, NON_ALNUM)

    private val LETTER_SPACE_DIGIT = Regex("""(\p{L}) (\p{N})""")

    /** For guide matching: a number joined to the word before it, so "HBO 2" and "HBO2" meet (GitHub issue #9). */
    fun guideKey(name: String): String = LETTER_SPACE_DIGIT.replace(normalize(name), "$1$2")

    /** The older form, Latin letters and digits only: channel keys keep it so favourites stay attached. */
    fun latinOnly(name: String): String = normalize(name, NON_LATIN_ALNUM)

    /** The name's words as written, without the country prefix and quality tags: "UK: BBC One FHD" → [BBC, One]. */
    fun words(name: String): List<String> {
        val all = NON_ALNUM.split(COUNTRY_PREFIX.replace(name, "")).filter { it.isNotEmpty() }
        return all.filterNot { QUALITY.matches(it.lowercase()) }.ifEmpty { all }
    }

    /** The country prefix in lower case ("UK | BBC One" → "uk"), or null. */
    fun country(name: String): String? = COUNTRY_PREFIX.find(name)?.value?.filter(Char::isLetter)?.lowercase()

    private fun normalize(name: String, separators: Regex): String {
        val withoutPrefix = COUNTRY_PREFIX.replace(name, "")
        val ascii = MARKS.replace(Normalizer.normalize(withoutPrefix, Normalizer.Form.NFD), "")
        val words = separators.replace(ascii.lowercase(), " ")
        val stripped = QUALITY.replace(words, " ")
        return SPACES.replace(stripped, " ").trim().ifEmpty { SPACES.replace(words, " ").trim() }
    }
}

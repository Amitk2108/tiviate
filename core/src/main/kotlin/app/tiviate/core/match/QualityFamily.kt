package app.tiviate.core.match

/**
 * GitHub #202: the quality copies of one channel ("DAZN F1 4K", "DAZN F1 FHD", "DAZN F1 HD") share a family, so a list
 * can show one row and play the others as its sources. The country or language tag stays in the family ("DE: Sport1 HD"
 * and "TR: Sport1 HD" are different channels), and so does every word that isn't about the picture ("Sky Sport 1 HD"
 * and "Sky Sport 2 HD" stay apart; "Canal+ HD" isn't "Canal HD").
 */
object QualityFamily {
    private val QUALITY = Regex(
        """(?i)(?<![\p{L}\p{N}])(8k|4k|uhd|ultra\s?hd|fhd|full\s?hd|hd\+?|sd|hevc|h\.?26[45]|x26[45]|raw|\d{3,4}\s?[pi]|\d{2,3}\s?fps|hdr(?:10)?)(?![\p{L}\p{N}])""",
    )
    private val SEPARATORS = Regex("""[^\p{L}\p{N}+]+""")

    /** [name] without what it says about the picture, for comparing; null when nothing is left. */
    fun of(name: String): String? = SEPARATORS.replace(QUALITY.replace(name, " ").lowercase(), " ").trim().ifEmpty { null }

    /** Higher is a better picture: 8K 6, 4K 5, Full HD 4, HD 3, unmarked 2, SD 1. */
    fun rank(name: String): Int {
        val l = name.lowercase()
        fun has(vararg words: String) = words.any { w -> Regex("""(?<![\p{L}\p{N}])$w(?![\p{L}\p{N}])""").containsMatchIn(l) }
        return when {
            has("8k", "4320p") -> 6
            has("4k", "uhd", "ultra\\s?hd", "2160p") -> 5
            has("fhd", "full\\s?hd", "1080[pi]") -> 4
            has("hd\\+?", "720p") -> 3
            has("sd", "480[pi]", "576[pi]") -> 1
            else -> 2
        }
    }
}

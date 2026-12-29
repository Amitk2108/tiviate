package app.tiviate.core.match

/**
 * GitHub #202: the quality copies of one channel ("DAZN F1 4K", "DAZN F1 FHD", "DAZN F1 HD") share a family, so a list
 * can show one row and play the others as its sources. The country or language tag stays in the family ("DE: Sport1 HD"
 * and "TR: Sport1 HD" are different channels), and so does every word that isn't about the picture ("Sky Sport 1 HD"
 * and "Sky Sport 2 HD" stay apart; "Canal+ HD" isn't "Canal HD").
 */
object QualityFamily {
    /** Raised when [of] or [rank] change: stored families are worked out again (Tiviate's start). */
    const val VERSION = 2

    private val QUALITY = Regex(
        """(?i)(?<![\p{L}\p{N}])(8k|4k|uhd|ultra\s?hd|fhd|full\s?hd|hd\+?|sd|hevc|h\.?26[45]|x26[45]|raw|\d{3,4}\s?[pi]|\d{2,3}\s?fps|hdr(?:10)?)(?![\p{L}\p{N}])""",
    )
    /** A height without p or i ("Dazn F1 HD 1080"): read as one only beside another quality word, not as a channel's number. */
    private val BARE_HEIGHT = Regex("""(?<![\p{L}\p{N}])(4320|2160|1080|720|576|480)(?![\p{L}\p{N}])""")
    /** A provider's letter for another copy at the end ("Dazn F1 HD 1080 (B)"); longer tags such as "(OR)" stay. */
    private val COPY_LETTER = Regex("""\(\s*\p{L}\s*\)\s*$""")
    private val SEPARATORS = Regex("""[^\p{L}\p{N}+]+""")

    /** [name] without what it says about the picture, for comparing; null when nothing is left. */
    fun of(name: String): String? {
        var rest = COPY_LETTER.replace(name, " ")
        if (QUALITY.containsMatchIn(rest)) rest = BARE_HEIGHT.replace(rest, " ")
        return SEPARATORS.replace(QUALITY.replace(rest, " ").lowercase(), " ").trim().ifEmpty { null }
    }

    /**
     * Higher is a better picture: 8K 6, 4K 5, Full HD 4, HD 3, unmarked 2, SD 1. A height says more than a label: Romerski's
     * provider calls 1080 lines "HD 1080" and 720 lines "HD" (GitHub #202).
     */
    fun rank(name: String): Int {
        val height = HEIGHTS.find(name)?.groupValues?.get(1)
            ?: BARE_HEIGHT.find(name)?.groupValues?.get(1)?.takeIf { QUALITY.containsMatchIn(BARE_HEIGHT.replace(name, " ")) }
        height?.let { h -> return when (h.toInt()) { 4320 -> 6; 2160 -> 5; 1080 -> 4; 720 -> 3; else -> 1 } }
        return RANKS.firstOrNull { (words, _) -> words.containsMatchIn(name) }?.second ?: 2
    }

    private val HEIGHTS = Regex("""(?i)(?<![\p{L}\p{N}])(4320|2160|1080|720|576|480)\s?[pi](?![\p{L}\p{N}])""")

    /** How well a copy of [rank] suits a viewer who wants [preferred] first (higher fits better): the same, else the best below, else the nearest above. */
    fun fit(rank: Int, preferred: Int): Int = if (rank <= preferred) 100 + rank else 100 - rank

    // Compiled once: every channel of a playlist update is ranked (lists run to 100,000 rows).
    private val RANKS = listOf(
        6 to listOf("8k", "4320p"),
        5 to listOf("4k", "uhd", "ultra\\s?hd", "2160p"),
        4 to listOf("fhd", "full\\s?hd", "1080[pi]"),
        3 to listOf("hd\\+?", "720p"),
        1 to listOf("sd", "480[pi]", "576[pi]"),
    ).map { (rank, words) -> Regex("""(?i)(?<![\p{L}\p{N}])(${words.joinToString("|")})(?![\p{L}\p{N}])""") to rank }
}

package app.tiviate.core.match

/**
 * Discussion #177: films, series and groups for adults, as far as an IPTV list shows it. Providers send no age ratings, so
 * this goes by plain markers only: "XXX", "18+", "porn", "erotic" in a name; "Adult" or "For adults" as a group's name too
 * ("Adult Swim" is cartoons, "Young Adult" a genre).
 */
object Adult {
    // shortcut: "XXX" also hides the Vin Diesel film of that name; parents asked to hide too much rather than too little.
    private val MARKER = Regex(
        """(?<![\p{L}\p{N}])(xxx|porn\p{L}*|порн\p{L}*|18\s?\+|\+\s?18|erotic\p{L}*|erotik\p{L}*|érotique\p{L}*|эроти\p{L}*|hentai)(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE,
    )
    private val GROUP = Regex(
        """(?<![\p{L}\p{N}])(adults?|adulti|adultos|adulte|erwachsene|volwassenen|взрослы\p{L}*)(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_ADULT = Regex("""adult\s+swim|young\s+adult""", RegexOption.IGNORE_CASE)

    /** A film's or a series' name marked for adults. */
    fun title(name: String): Boolean = MARKER.containsMatchIn(name)

    /** A group (category) of films or series for adults. */
    fun group(name: String?): Boolean =
        name != null && (MARKER.containsMatchIn(name) || (GROUP.containsMatchIn(name) && !NOT_ADULT.containsMatchIn(name)))
}

package app.tiviate.core.match

/**
 * The country a playlist group's name starts with ("UK | SPORTS", "|DE| News", "[FR] Cinéma"), for Choose countries
 * (an imd-tv idea, 0.7.4). Two letters count, three only when they are a country's ("USA", not "VIP").
 */
object GroupCountry {
    private val PREFIX = Regex("""^\s*([A-Za-z]{2,3})\s*(?:[:|]|\s-\s)""")
    private val BRACKETED = Regex("""^\s*[|\[(]\s*([A-Za-z]{2,4})\s*[|\])]""")
    // Not "NO": that is Norway ("NO| NORWAY VIP", "NO: NRK1"), and its groups stayed whatever countries were chosen.
    private val NOT_COUNTRIES = setOf("HD", "SD", "TV", "FM", "OK", "MY", "ON")
    private val THREE = setOf(
        "USA", "UAE", "KSA", "ARB", "ARA", "LAT", "POR", "ESP", "GER", "FRA", "ITA", "NED", "BEL", "SUI", "AUT", "POL",
        "TUR", "GRE", "IND", "PAK", "CAN", "AUS", "BRA", "MEX", "ARG", "RUS", "UKR", "ROM", "ROU", "SWE", "NOR", "DEN",
        "FIN", "IRL", "ISR", "IRN", "JPN", "KOR", "CHN", "AFR", "CZE", "SVK", "HUN", "BUL", "SRB", "CRO", "ALB", "EXYU",
    )

    fun of(group: String): String? {
        // Styled letters ("ᴺᴼ| NORWAY", "ⓅⓁ: Sport", "ＵＫ | News") read as plain ones.
        val name = java.text.Normalizer.normalize(group, java.text.Normalizer.Form.NFKC)
        val code = (PREFIX.find(name) ?: BRACKETED.find(name))?.groupValues?.get(1)?.uppercase() ?: return null
        return when {
            code.length == 2 -> code.takeIf { it !in NOT_COUNTRIES }
            else -> code.takeIf { it in THREE }
        }
    }
}

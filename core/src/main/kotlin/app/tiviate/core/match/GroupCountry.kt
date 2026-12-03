package app.tiviate.core.match

/**
 * The country a playlist group's name starts with ("UK | SPORTS", "|DE| News", "[FR] Cinéma"), for Choose countries
 * (an imd-tv idea, 0.7.4). Two letters count, three only when they are a country's ("USA", not "VIP").
 */
object GroupCountry {
    private val PREFIX = Regex("""^\s*([A-Za-z]{2,3})\s*(?:[:|]|\s-\s)""")
    private val BRACKETED = Regex("""^\s*[|\[(]\s*([A-Za-z]{2,4})\s*[|\])]""")
    private val NOT_COUNTRIES = setOf("HD", "SD", "TV", "FM", "OK", "MY", "ON", "NO")
    private val THREE = setOf(
        "USA", "UAE", "KSA", "ARB", "ARA", "LAT", "POR", "ESP", "GER", "FRA", "ITA", "NED", "BEL", "SUI", "AUT", "POL",
        "TUR", "GRE", "IND", "PAK", "CAN", "AUS", "BRA", "MEX", "ARG", "RUS", "UKR", "ROM", "ROU", "SWE", "NOR", "DEN",
        "FIN", "IRL", "ISR", "IRN", "JPN", "KOR", "CHN", "AFR", "CZE", "SVK", "HUN", "BUL", "SRB", "CRO", "ALB", "EXYU",
    )

    fun of(group: String): String? {
        val code = (PREFIX.find(group) ?: BRACKETED.find(group))?.groupValues?.get(1)?.uppercase() ?: return null
        return when {
            code.length == 2 -> code.takeIf { it !in NOT_COUNTRIES }
            else -> code.takeIf { it in THREE }
        }
    }
}

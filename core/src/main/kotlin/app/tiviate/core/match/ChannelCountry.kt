package app.tiviate.core.match

/**
 * The country a channel is tagged with, as an upper-case code ("US", "GB", "CA"): from its name's prefix ("US | ESPN",
 * "UK: Sky Sports"), a tag at its end ("ESPN (US)", "TSN 1 CA") or its group ("USA | SPORTS"). Null when untagged.
 */
object ChannelCountry {
    private val SUFFIX = Regex("""[\s(\[|]([A-Za-z]{2,3})[)\]|]?(?:\s+(?:4K|UHD|FHD|HD|SD|HEVC))*\s*$""", RegexOption.IGNORE_CASE)
    private val ALIASES = mapOf("USA" to "US", "UK" to "GB", "CAN" to "CA", "GER" to "DE", "ESP" to "ES", "FRA" to "FR", "ITA" to "IT", "POR" to "PT", "NED" to "NL")
    /** Codes a name may end with; "HD", "TV" and the like are not countries. */
    private val ENDINGS = setOf("US", "USA", "UK", "GB", "CA", "CAN", "IE", "AU", "NZ", "DE", "ES", "FR", "IT", "PT", "NL", "BE", "MX", "IN")

    fun of(name: String, group: String? = null): String? {
        val plain = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC)
        val prefix = NameNormalizer.country(plain)?.uppercase()?.takeIf { GroupCountry.of("$it|") != null }
        val suffix = SUFFIX.find(plain)?.groupValues?.get(1)?.uppercase()?.takeIf { it in ENDINGS }
        val code = prefix ?: suffix ?: group?.let(GroupCountry::of) ?: return null
        return ALIASES[code] ?: code
    }
}

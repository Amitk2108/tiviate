package app.tiviate.core.m3u

/** Attributes from the `#EXTM3U` header line, e.g. `url-tvg` EPG locations. */
data class M3uHeader(val epgUrls: List<String>, val attrs: Map<String, String>)

/** One playable playlist entry. Blank attribute values are normalised to null. */
data class M3uEntry(
    val name: String,
    val url: String,
    val tvgId: String?,
    val tvgName: String?,
    val tvgLogo: String?,
    val groupTitle: String?,
    val tvgChno: Int?,
    val catchup: String?,
    val catchupSource: String?,
    val catchupDays: Int?,
    val userAgent: String?,
    val referrer: String?,
    val attrs: Map<String, String>,
    /** DRM from `#KODIPROP` lines: the scheme (widevine, clearkey, playready) and its `license_key`. */
    val drmScheme: String? = null,
    val drmLicense: String? = null,
    /** `inputstream.adaptive.manifest_type` (mpd, hls…), for links that don't show it. */
    val manifestType: String? = null,
    /** Other request headers (a cookie…) from `#EXTHTTP:{…}` or a Kodi-style `link|Name=value&…`. */
    val headers: Map<String, String> = emptyMap(),
)

/** Per-title playback metadata. Never append a licence or headers to a URL, a progress key or a log. */
data class VodPlayback(
    val drmScheme: String?,
    val drmLicense: String?,
    val manifestType: String?,
    val headers: String? = null,
) {
    override fun toString() = "VodPlayback(drmScheme=$drmScheme, manifestType=$manifestType)"

    companion object {
        fun from(entry: M3uEntry) = VodPlayback(
            entry.drmScheme, entry.drmLicense, entry.manifestType,
            StoredHeaders.encode(entry.headers + listOfNotNull(entry.referrer?.let { "Referer" to it })),
        )
    }
}

/** A channel's extra request headers as stored: one "Name: value" per line. */
object StoredHeaders {
    fun encode(headers: Map<String, String>): String? =
        headers.entries.joinToString("\n") { (k, v) -> "${k.trim()}: ${v.replace('\r', ' ').replace('\n', ' ').trim()}" }.ifEmpty { null }

    fun decode(stored: String?): Map<String, String> = stored.orEmpty().lineSequence()
        .mapNotNull { line -> line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim() to line.substring(it + 1).trim() } }
        .toMap()
}

/** [hlsStream]: the "playlist" was one HLS stream (its own variants or segments), not a channel list. */
data class M3uStats(val entries: Int, val skipped: Int, val hlsStream: Boolean = false)

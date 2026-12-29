package app.tiviate.data.sync

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Report 448: guide links as playlists write them. A link relative to the playlist (url-tvg="epg.php?…") is read against
 * the playlist's own address; a bare "host.tld/guide.xml" gets http://. Full links, and the Stalker portal's own guide,
 * stay as they are.
 */
internal object GuideLinks {

    /** Each link of the comma list [links], as above; [playlistUrl] is the playlist's address (null for a file). */
    fun resolve(links: String, playlistUrl: String?): String =
        links.split(',').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",") { one(it, playlistUrl) }

    private fun one(link: String, playlistUrl: String?): String {
        if ("://" in link || link.startsWith(EpgSyncer.PORTAL_GUIDE) || link.startsWith("content:") || link.startsWith("file:")) return link
        val base = playlistUrl?.toHttpUrlOrNull()
        // "epgshare01.online/guide.xml.gz": a host first, not a path of the playlist's server ("epg.xml.gz" is a file).
        if (hostFirst(link)) return "http://$link"
        return base?.resolve(link)?.toString() ?: link
    }

    private fun hostFirst(link: String): Boolean {
        val head = link.substringBefore('/').substringBefore('?').substringBefore(':')
        val labels = head.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() || !LABEL.matches(it) }) return false
        val last = labels.last().lowercase()
        return last.length >= 2 && last.all { it in 'a'..'z' } && last !in FILE_TYPES && (link.length == head.length || link[head.length] in "/:")
    }

    private val LABEL = Regex("""[A-Za-z0-9-]+""")
    private val FILE_TYPES = setOf("xml", "gz", "xz", "zip", "php", "json", "txt", "m3u", "m3u8", "asp", "aspx", "jsp", "cgi", "html", "htm", "epg")
}

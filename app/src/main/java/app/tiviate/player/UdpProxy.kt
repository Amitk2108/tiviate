package app.tiviate.player

/**
 * "UDP proxy" (Settings): multicast links (udp://, rtp://) go through a udpxy-style proxy on the home network,
 * e.g. udp://@239.1.1.1:1234 → http://192.168.1.1:4022/udp/239.1.1.1:1234.
 */
object UdpProxy {
    fun rewrite(url: String, proxy: String?): String {
        val base = proxy?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { if ("://" in it) it else "http://$it" } ?: return url
        val scheme = url.substringBefore("://", "").lowercase()
        if (scheme != "udp" && scheme != "rtp") return url
        return "$base/$scheme/${url.substringAfter("://").removePrefix("@")}"
    }
}

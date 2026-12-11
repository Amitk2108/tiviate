package app.tiviate.core.xtream

/**
 * A provider's backup addresses: providers often give two or three, and when one is down the same
 * account answers on another. Links differ only in their scheme://host:port, so a link moves by swapping that part.
 */
object XtreamServers {

    /** The backup addresses as typed (commas, spaces or lines between them), each like the server field, once. */
    fun parse(text: String?): List<String> =
        text.orEmpty().split(',', ' ', '\n', ';', '\t').map { it.trim() }.filter { it.isNotEmpty() }.map(XtreamUrls::normalizeServer).distinct()

    /** [url] (on [main]) on each of [backups] in turn; empty when [url] isn't on [main]. */
    fun onBackups(url: String, main: String?, backups: List<String>): List<String> {
        val m = main?.let(XtreamUrls::normalizeServer) ?: return emptyList()
        if (!url.startsWith("$m/")) return emptyList()
        val path = url.removePrefix(m)
        return backups.filter { it != m }.map { it + path }
    }
}

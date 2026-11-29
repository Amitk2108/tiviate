package app.tiviate.core.xtream

import java.net.URLDecoder

/**
 * The Xtream login inside an Xtream panel's M3U link, `http(s)://host[:port][/prefix]/get.php?username=…&password=…`
 * (server = everything before `/get.php`); null for any other link.
 */
fun xtreamCredentialsFromM3uUrl(url: String): XtreamCredentials? {
    val link = url.trim()
    val scheme = link.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return null
    val rest = link.substringAfter("://").substringBefore('#')
    val path = rest.substringBefore('?')
    if (!path.endsWith(GET_PHP, ignoreCase = true)) return null
    val query = rest.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
    val username = query["username"]?.let(::decode)?.takeIf { it.isNotEmpty() } ?: return null
    val password = query["password"]?.let(::decode)?.takeIf { it.isNotEmpty() } ?: return null
    return XtreamCredentials("$scheme://${path.dropLast(GET_PHP.length)}", username, password)
}

private const val GET_PHP = "/get.php"

/** As the panel (PHP) reads its query: "+" is a space. A stray "%" can't be decoded: the value is then taken as written. */
private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

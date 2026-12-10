package app.tiviate.core.stalker

import app.tiviate.core.meta.array
import app.tiviate.core.meta.long
import app.tiviate.core.meta.obj
import app.tiviate.core.meta.reader
import app.tiviate.core.meta.string
import com.squareup.moshi.JsonReader
import okio.BufferedSource

/** A live channel of a Stalker (Ministra) portal. [cmd] is the portal's own command, turned into a link at play time. */
data class StalkerChannel(
    val id: String,
    val name: String,
    val number: Int?,
    val cmd: String,
    val logo: String?,
    val genreId: String?,
    val xmltvId: String?,
)

/** Addresses, as providers write them and as the portal's API wants them. */
object StalkerUrls {

    /** The API addresses to try for a portal address ("http://host:8080/c/", "…/stalker_portal/c", "host"), in order. */
    fun endpoints(portal: String): List<String> {
        var u = portal.trim().trimEnd('/')
        if (u.isEmpty()) return emptyList()
        if ("://" !in u) u = "http://$u"
        if (u.endsWith(".php")) return listOf(u)
        val boxPage = u.endsWith("/c") // the page a MAG box opens: the API sits beside it
        u = u.removeSuffix("/c")
        return when {
            u.endsWith("/stalker_portal") -> listOf("$u/server/load.php")
            boxPage -> listOf("$u/portal.php", "$u/server/load.php")
            else -> listOf("$u/portal.php", "$u/server/load.php", "$u/stalker_portal/server/load.php")
        }
    }

    /** "00:1A:79:AB:CD:EF" from any common writing of a MAC address; null when it isn't one. */
    fun mac(input: String): String? {
        val hex = input.trim().replace(SEPARATORS, "").uppercase()
        if (hex.length != 12 || !hex.all { it in '0'..'9' || it in 'A'..'F' }) return null
        return hex.chunked(2).joinToString(":")
    }

    /** The link in a portal command ("ffmpeg http://…", "ffrt http://…"); null when there is none. */
    fun streamUrl(cmd: String): String? =
        cmd.trim().split(WHITESPACE).lastOrNull { part -> SCHEMES.any { part.startsWith(it) } }

    /**
     * What a command's link looks like, for reports (report #150: one stream server reset every connection): the
     * command's prefix, the server, how deep the path is and its file type, and the parameter names. No login, MAC,
     * id or token: values are left out but for the format.
     */
    fun shape(cmd: String): String {
        val url = streamUrl(cmd)
        val prefix = cmd.trim().split(WHITESPACE).firstOrNull()?.takeIf { p -> p.isNotEmpty() && SCHEMES.none { p.startsWith(it) } }
        val link = url?.let { u ->
            runCatching {
                val uri = java.net.URI(u)
                val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80
                val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
                val path = segments.mapIndexed { i, seg ->
                    val name = seg.substringBeforeLast('.')
                    when {
                        i < segments.lastIndex || '.' !in seg -> "•"
                        name.lowercase() in KNOWN_NAMES -> seg
                        else -> "•." + seg.substringAfterLast('.')
                    }
                }.joinToString("/", prefix = "/")
                val query = uri.rawQuery?.split('&')?.filter { it.isNotEmpty() }?.joinToString("&", prefix = "?") { pair ->
                    val key = pair.substringBefore('=')
                    if (key.lowercase() in SHOWN_VALUES) pair else "$key=•"
                }.orEmpty()
                "${uri.scheme}://${uri.host}:$port $path$query"
            }.getOrNull()
        }
        return listOfNotNull(prefix, link ?: "(no link)").joinToString(" · ")
    }

    private val KNOWN_NAMES = setOf("live", "index", "play", "playlist", "stream", "master", "mono", "chunks", "tracks-v1a1")
    private val SHOWN_VALUES = setOf("extension", "type", "format", "output")

    private val SEPARATORS = Regex("""[:\-.\s]""")
    private val WHITESPACE = Regex("""\s+""")
    private val SCHEMES = listOf("http://", "https://", "rtmp://", "rtsp://", "udp://", "rtp://")
}

/** The portal's answers, all wrapped in {"js": …}. Anything else (a web page, an error text) reads as nothing. */
object StalkerJson {

    fun token(src: BufferedSource): String? = js(src) { r ->
        var token: String? = null
        obj(r) { n -> if (n == "token") { token = string(r); true } else false }
        token
    }

    /** Genre id → name; the portal's "All" (id "*") is not a group. */
    fun genres(src: BufferedSource): Map<String, String> = js(src) { r ->
        val out = LinkedHashMap<String, String>()
        array(r) {
            var id: String? = null
            var title: String? = null
            obj(r) { n ->
                when (n) {
                    "id" -> { id = string(r); true }
                    "title" -> { title = string(r); true }
                    else -> false
                }
            }
            val key = id
            val name = title
            if (key != null && key != "*" && name != null) out[key] = name
        }
        out
    } ?: emptyMap()

    fun channels(src: BufferedSource): List<StalkerChannel> = js(src) { r ->
        val out = ArrayList<StalkerChannel>()
        obj(r) { n -> if (n == "data") { array(r) { channel(r)?.let(out::add) }; true } else false }
        out
    } ?: emptyList()

    /** The playable link create_link answers with. */
    fun link(src: BufferedSource): String? = js(src) { r ->
        var cmd: String? = null
        obj(r) { n -> if (n == "cmd") { cmd = string(r); true } else false }
        cmd?.let(StalkerUrls::streamUrl)
    }

    private fun channel(r: JsonReader): StalkerChannel? {
        var id: String? = null
        var name: String? = null
        var number: Int? = null
        var cmd: String? = null
        var logo: String? = null
        var genre: String? = null
        var xmltv: String? = null
        obj(r) { n ->
            when (n) {
                "id" -> { id = string(r); true }
                "name" -> { name = string(r); true }
                "number" -> { number = long(r)?.toInt(); true }
                "cmd" -> { cmd = string(r); true }
                "logo" -> { logo = string(r); true }
                "tv_genre_id" -> { genre = string(r); true }
                "xmltv_id" -> { xmltv = string(r); true }
                else -> false
            }
        }
        return StalkerChannel(id ?: return null, name ?: return null, number, cmd ?: return null, logo, genre, xmltv)
    }

    /** Reads the answer's "js" with [read]; null when the answer isn't the portal's. */
    private fun <T> js(src: BufferedSource, read: (JsonReader) -> T): T? = runCatching {
        val r = reader(src)
        var out: T? = null
        obj(r) { n -> if (n == "js") { out = read(r); true } else false }
        out
    }.getOrNull()
}

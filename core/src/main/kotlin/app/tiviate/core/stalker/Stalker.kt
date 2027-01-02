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
    /** Days of archive (tv_archive); null when the channel has none (GitHub #111). */
    val archiveDays: Int? = null,
    /**
     * Whether a MAG box asks create_link for this channel's link (use_http_tmp_link or use_load_balancing): it plays the
     * channel's own link otherwise. Null when the portal doesn't say.
     */
    val tempLink: Boolean? = null,
)

/**
 * A film or a series in a portal's lists (type=vod / type=series, GitHub #108). [cmd] is turned into a link at play time;
 * [isSeries]: an old-style portal lists series among its films.
 */
data class StalkerVod(
    val id: String,
    val name: String,
    val cmd: String?,
    val poster: String?,
    val categoryId: String?,
    val rating: String?,
    val year: String?,
    val plot: String?,
    val genre: String?,
    val director: String?,
    val cast: String?,
    val addedAt: Long?,
    val isSeries: Boolean,
)

/** One season of a portal series: its command, played with the episode's number (create_link's "series"). */
data class StalkerSeason(val number: Int, val name: String, val cmd: String, val episodes: List<Int>)

/** A programme in the portal's own guide: its id makes the archive link. */
data class StalkerProgramme(val id: String, val startSec: Long, val stopSec: Long, val archived: Boolean, val title: String? = null, val description: String? = null)

/** A programme of the portal's guide for its channels (get_epg_info, GitHub #142). */
data class StalkerGuideEntry(val title: String, val description: String?, val startSec: Long, val stopSec: Long)

/**
 * What the portal says about the box (get_profile). [status] as the portal's own page reads it: 0 let in, 1 refused, 2 a
 * login and password wanted. [message]: its reason, in its own words. [otherDevice]: the portal knows this MAC with another
 * Device ID. It then shows viewers "Your STB is damaged", and the real reason only beside it (GitHub #142).
 */
data class StalkerProfile(val status: Int?, val message: String?, val otherDevice: Boolean = false)

/** One page of a portal list and how many items the whole list has. */
data class StalkerPage<T>(val items: List<T>, val total: Int?, val perPage: Int?)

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

    fun token(src: BufferedSource): String? = handshake(src)?.first

    /** The handshake's token and its random number, which goes back with a box's full profile. */
    fun handshake(src: BufferedSource): Pair<String, String?>? = js(src) { r ->
        var token: String? = null
        var random: String? = null
        obj(r) { n ->
            when (n) {
                "token" -> { token = string(r); true }
                "random" -> { random = string(r); true }
                else -> false
            }
        }
        token?.let { it to random }
    }

    fun profile(src: BufferedSource): StalkerProfile? = js(src) { r ->
        var status: Int? = null
        var message: String? = null
        var blocked: String? = null
        obj(r) { n ->
            when (n) {
                "status" -> { status = long(r)?.toInt(); true }
                "msg" -> { message = string(r); true }
                "block_msg" -> { blocked = string(r); true }
                else -> false
            }
        }
        StalkerProfile(status, (blocked ?: message)?.replace(TAGS, " ")?.replace(SPACES, " ")?.trim()?.take(200)?.ifEmpty { null },
            otherDevice = message?.let { OTHER_DEVICE.containsMatchIn(it) } == true || blocked?.contains("STB is damaged", ignoreCase = true) == true)
    }

    private val OTHER_DEVICE = Regex("device[ _]conflict|device_id\\d? mismatch", RegexOption.IGNORE_CASE)

    private val TAGS = Regex("<[^>]*>")
    private val SPACES = Regex("\\s+")

    /**
     * When the subscription ends, from the portal's account page (Reddit, kaczi99); null when it doesn't say. Many portals
     * put the date into "phone".
     */
    fun expires(src: BufferedSource): Long? = js(src) { r ->
        val dates = HashMap<String, Long>()
        obj(r) { n -> if (n in EXPIRY_FIELDS) { string(r)?.let(::day)?.let { dates[n] = it }; true } else false }
        EXPIRY_FIELDS.firstNotNullOfOrNull(dates::get)
    }

    private val EXPIRY_FIELDS = listOf("end_date", "expire_billing_date", "tariff_expired_date", "phone")
    private val DAY_FORMATS = listOf("MMMM d, yyyy, h:mm a", "MMMM d, yyyy", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd", "dd.MM.yyyy")

    private fun day(s: String): Long? = DAY_FORMATS.firstNotNullOfOrNull { f ->
        runCatching { java.text.SimpleDateFormat(f, java.util.Locale.ENGLISH).apply { isLenient = false }.parse(s.trim())?.time }.getOrNull()
    }?.takeIf { it > 946_684_800_000L } // a real one, not 0000-00-00 or a phone number read as a year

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

    /** A page of films or series (get_ordered_list). */
    fun vodPage(src: BufferedSource): StalkerPage<StalkerVod> = page(src) { r -> vod(r) } ?: StalkerPage(emptyList(), 0, null)

    /** A series' seasons (get_ordered_list with movie_id): each with its command and the numbers of its episodes. */
    fun seasons(src: BufferedSource): List<StalkerSeason> = page(src) { r -> season(r) }?.items.orEmpty()
        .mapIndexed { i, s -> if (s.number > 0) s else s.copy(number = i + 1) }

    /** A page of the portal's guide for one channel (get_simple_data_table). */
    fun programmes(src: BufferedSource): StalkerPage<StalkerProgramme> = page(src) { r -> programme(r) } ?: StalkerPage(emptyList(), 0, null)

    /**
     * The portal's guide for every channel at once (itv get_epg_info, GitHub #142): {"js":{"data":{"<channel id>":[…]}}},
     * as channel id and programme pairs; null when the answer isn't the portal's.
     */
    fun guide(src: BufferedSource): List<Pair<String, StalkerGuideEntry>>? = js(src) { r ->
        val out = ArrayList<Pair<String, StalkerGuideEntry>>()
        obj(r) { n ->
            if (n != "data") return@obj false
            if (r.peek() != JsonReader.Token.BEGIN_OBJECT) { r.skipValue(); return@obj true } // [] when the portal has none
            r.beginObject()
            while (r.hasNext()) {
                val channel = r.nextName()
                if (r.peek() != JsonReader.Token.BEGIN_ARRAY) { r.skipValue(); continue }
                array(r) { guideEntry(r)?.let { out += channel to it } }
            }
            r.endObject()
            true
        }
        out
    }

    private fun guideEntry(r: JsonReader): StalkerGuideEntry? {
        var title: String? = null
        var description: String? = null
        var start: Long? = null
        var stop: Long? = null
        obj(r) { n ->
            when (n) {
                "name" -> { title = string(r)?.trim(); true }
                "descr" -> { description = string(r)?.trim()?.ifEmpty { null }; true }
                "start_timestamp" -> { start = long(r); true }
                "stop_timestamp" -> { stop = long(r); true }
                else -> false
            }
        }
        val from = start ?: return null
        val to = stop?.takeIf { it > from } ?: return null
        return StalkerGuideEntry(title?.ifEmpty { null } ?: return null, description, from, to)
    }

    /** The playable link create_link answers with. */
    fun link(src: BufferedSource): String? = js(src) { r ->
        var cmd: String? = null
        // {"js":{"cmd":"ffmpeg http://…"}}, or on some portals {"js":"ffmpeg http://…"}.
        if (r.peek() == JsonReader.Token.STRING) cmd = string(r)
        else obj(r) { n -> if (n == "cmd") { cmd = string(r); true } else false }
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
        var archive = false
        var duration: Long? = null
        var tempLink: Boolean? = null
        obj(r) { n ->
            when (n) {
                "id" -> { id = string(r); true }
                "name" -> { name = string(r); true }
                "number" -> { number = long(r)?.toInt(); true }
                "cmd" -> { cmd = string(r); true }
                "logo" -> { logo = string(r); true }
                "tv_genre_id" -> { genre = string(r); true }
                "xmltv_id" -> { xmltv = string(r); true }
                "tv_archive", "archive" -> { archive = truthy(string(r)) || archive; true }
                "tv_archive_duration" -> { duration = long(r); true }
                "use_http_tmp_link", "use_load_balancing" -> { string(r)?.let { tempLink = truthy(it) || tempLink == true }; true }
                else -> false
            }
        }
        return StalkerChannel(id ?: return null, name ?: return null, number, cmd ?: return null, logo, genre, xmltv, if (archive) archiveDays(duration) else null, tempLink)
    }

    /**
     * tv_archive_duration is in hours on Ministra portals and in days on portals that copy its API: a long one is hours.
     * shortcut: 15 or more counts as hours; ask a reporter for their portal's answer if an archive length looks wrong.
     */
    internal fun archiveDays(duration: Long?): Int = when {
        duration == null || duration <= 0 -> 7
        duration >= 15 -> ((duration + 23) / 24).toInt()
        else -> duration.toInt()
    }

    private fun truthy(v: String?) = v == "1" || v.equals("true", ignoreCase = true)

    private fun vod(r: JsonReader): StalkerVod? {
        val f = HashMap<String, String?>()
        obj(r) { n ->
            when (n) {
                "id", "name", "cmd", "screenshot_uri", "category_id", "rating_imdb", "year", "description", "genres_str",
                "director", "actors", "added", "is_series", "o_name" -> { f[n] = string(r); true }
                else -> false
            }
        }
        val id = f["id"] ?: return null
        val name = f["name"] ?: f["o_name"] ?: return null
        return StalkerVod(
            id, name, f["cmd"], f["screenshot_uri"], f["category_id"], f["rating_imdb"]?.takeUnless { it == "0" || it == "N/A" },
            f["year"]?.takeUnless { it == "0" || it == "N/A" }, f["description"], f["genres_str"], f["director"], f["actors"],
            f["added"]?.let(::time), truthy(f["is_series"]),
        )
    }

    private fun season(r: JsonReader): StalkerSeason? {
        var name: String? = null
        var cmd: String? = null
        var number = 0
        var episodes: List<Int> = emptyList()
        obj(r) { n ->
            when (n) {
                "name" -> { name = string(r); true }
                "cmd" -> { cmd = string(r); true }
                "season_number" -> { number = long(r)?.toInt() ?: 0; true }
                "series" -> { episodes = numbers(r); true }
                else -> false
            }
        }
        val title = name ?: return null
        if (number <= 0) number = SEASON_NUMBER.find(title)?.value?.toIntOrNull() ?: 0
        return StalkerSeason(number, title, cmd ?: return null, episodes)
    }

    private fun programme(r: JsonReader): StalkerProgramme? {
        var id: String? = null
        var start: Long? = null
        var stop: Long? = null
        var archived = false
        var title: String? = null
        var description: String? = null
        obj(r) { n ->
            when (n) {
                "id" -> { id = string(r); true }
                "start_timestamp" -> { start = long(r); true }
                "stop_timestamp" -> { stop = long(r); true }
                "mark_archive" -> { archived = truthy(string(r)); true }
                "name" -> { title = string(r)?.trim()?.ifEmpty { null }; true }
                "descr" -> { description = string(r)?.trim()?.ifEmpty { null }; true }
                else -> false
            }
        }
        return StalkerProgramme(id ?: return null, start ?: return null, stop ?: return null, archived, title, description)
    }

    /** [1, 2, 3] or ["1", "2"]: the episode numbers of a season. */
    private fun numbers(r: JsonReader): List<Int> {
        if (r.peek() != JsonReader.Token.BEGIN_ARRAY) { r.skipValue(); return emptyList() }
        val out = ArrayList<Int>()
        r.beginArray()
        while (r.hasNext()) long(r)?.toInt()?.let(out::add)
        r.endArray()
        return out
    }

    /** "2024-03-01 18:30:00" (the portal's time; taken as UTC, it only orders the list) in ms. */
    private fun time(s: String): Long? = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(s)?.time
    }.getOrNull()

    private fun <T> page(src: BufferedSource, item: (JsonReader) -> T?): StalkerPage<T>? = js(src) { r ->
        val out = ArrayList<T>()
        var total: Int? = null
        var perPage: Int? = null
        obj(r) { n ->
            when (n) {
                "data" -> { array(r) { item(r)?.let(out::add) }; true }
                "total_items" -> { total = long(r)?.toInt(); true }
                "max_page_items" -> { perPage = long(r)?.toInt(); true }
                else -> false
            }
        }
        StalkerPage(out, total, perPage)
    }

    private val SEASON_NUMBER = Regex("[0-9]+")

    /** Reads the answer's "js" with [read]; null when the answer isn't the portal's. What a portal writes after it doesn't matter. */
    private fun <T> js(src: BufferedSource, read: (JsonReader) -> T): T? {
        var out: T? = null
        runCatching {
            val r = reader(src)
            obj(r) { n -> if (n == "js") { out = read(r); true } else false }
        }
        return out
    }
}

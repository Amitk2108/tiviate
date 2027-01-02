package app.tiviate.data.stalker

import app.tiviate.core.stalker.StalkerChannel
import app.tiviate.core.stalker.StalkerJson
import app.tiviate.core.stalker.StalkerProfile
import app.tiviate.core.stalker.StalkerSeason
import app.tiviate.core.stalker.StalkerVod
import app.tiviate.core.stalker.StalkerUrls
import app.tiviate.data.sync.SyncException
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource

/**
 * A Stalker (Ministra) portal, spoken to the way a MAG set-top box does: a handshake gives a token, then come the
 * groups and channels, and each play asks for a fresh link (portals put short-lived tokens in them). One session per
 * portal and MAC; an expired token gets one new handshake.
 */
class StalkerPortal(private val http: OkHttpClient, private val zone: () -> String = { java.util.TimeZone.getDefault().id }) {

    data class Lineup(val groups: Map<String, String>, val channels: List<StalkerChannel>)

    /** [said]: what the portal answered to the box's profile. */
    private class Session(val endpoint: String, val token: String, val said: StalkerProfile?, val madeAt: Long = System.currentTimeMillis())

    private val sessions = ConcurrentHashMap<String, Session>()

    /**
     * Portals that gave nothing after the short profile: they get all that a box's own portal page sends, in its order
     * (report 656: portals at …/stalker_portal/c/ gave no channels, others did). shortcut: learnt again in each run of the app.
     */
    private val wantsWhole: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The portal's groups and channels; throws [SyncException] with a reason the viewer can act on. [box]: see [StalkerBox]. */
    fun lineup(portal: String, mac: String, userAgent: String?, box: String? = null): Lineup {
        var answer = ""
        val channels = call(portal, mac, userAgent, box, "type=itv&action=get_all_channels", must = true) { src ->
            src.request(80)
            answer = src.buffer.clone().let { it.readUtf8(minOf(80L, it.size)) }
            StalkerJson.channels(src).ifEmpty { null }
        } ?: throw SyncException(noChannels(sessions[key(portal, mac, box)]?.said, answer, mac, box))
        val groups = runCatching { call(portal, mac, userAgent, box, "type=itv&action=get_genres") { StalkerJson.genres(it).ifEmpty { null } } }.getOrNull()
        return Lineup(groups.orEmpty(), channels)
    }

    /** Why there are no channels, in the portal's own words where it has any; the log gets what it answered. */
    private fun noChannels(said: StalkerProfile?, answer: String, mac: String, box: String?): String {
        val reason = said?.message?.replace(mac, "•", ignoreCase = true)
        app.tiviate.data.EventLog.note(
            "Stalker",
            "no channels: the profile's status is ${said?.status ?: "unknown"}${reason?.let { " (\"$it\")" }.orEmpty()}, the channel list " +
                if (answer.trimStart().startsWith("{")) "is empty" else "says \"${answer.lineSequence().first().replace(mac, "•", ignoreCase = true)}\"",
        )
        return when {
            said?.status == 2 && StalkerBox.credentials(box) == null -> "This portal asks for a username and password. Add the ones your provider gave you to this playlist."
            said?.otherDevice == true && said.status != 0 ->
                "The portal knows this MAC address with another Device ID" + (reason?.let { " (it says: \"$it\")" }.orEmpty()) +
                    ". Another app or box used it before. Add that Device ID under Edit playlist → Advanced, or ask your provider to reset the box."
            reason != null && said.status != 0 -> "The portal refused this box: $reason"
            else -> "The portal sent no channels for this MAC address. Check the MAC your provider registered."
        }
    }

    /** A playable link for the portal command [cmd]: create_link's, else the command's own (when it isn't a placeholder). */
    fun link(portal: String, mac: String, cmd: String, userAgent: String?, box: String? = null, preferOwn: Boolean = false): String? {
        val own = StalkerLinks.ownLink(cmd)
        // As a MAG box does: the channel's own link unless the portal asks for create_link's (use_http_tmp_link).
        // Report 305: create_link's link answered 404 where the own one is real.
        if (preferOwn && own != null) {
            app.tiviate.data.EventLog.note("Stalker", "the channel's own link on ${server(own)}: ${StalkerUrls.shape(own)}")
            return own
        }
        val made = runCatching {
            call(portal, mac, userAgent, box, "type=itv&action=create_link&cmd=${enc(cmd)}&series=&forced_storage=undefined&disable_ad=0&download=0", must = own == null) {
                StalkerJson.link(it)
            }
        }.getOrNull()
        // Report #120 (a portal's streams wouldn't connect): the report says where the link came from and which server it names.
        app.tiviate.data.EventLog.note(
            "Stalker",
            when {
                made != null -> "create_link gave a link on ${server(made)}: ${StalkerUrls.shape(made)} (command: ${StalkerUrls.shape(cmd)})"
                own != null -> "no create_link answer; the channel's own link on ${server(own)}"
                else -> "no link: create_link answered nothing and the channel's link is a placeholder"
            },
        )
        return made ?: own
    }

    /**
     * The box is still here (a MAG box says so every 2 minutes while it plays): some portals end a box's streams after a
     * few minutes without it. False when the portal didn't answer.
     */
    fun stillHere(portal: String, mac: String, userAgent: String?, box: String? = null): Boolean = runCatching {
        call(portal, mac, userAgent, box, "type=watchdog&action=get_events&event_active_id=0&init=0&cur_play_type=1") { true }
    }.getOrNull() == true

    /** When the subscription ends, if the portal says so. Never with a new handshake when one is open: that could end the stream now playing. */
    fun expires(portal: String, mac: String, userAgent: String?, box: String? = null): Long? = runCatching {
        val s = session(portal, mac, userAgent, box, fresh = false)
        get(s.endpoint, "type=account_info&action=get_main_info", portal, mac, userAgent, s.token) { StalkerJson.expires(it) }
    }.getOrNull()

    /** Film or series groups (id → name) of [type] "vod" or "series"; empty when the portal has none. */
    /**
     * The portal's own TV guide for all its channels, [hours] ahead (GitHub #142), read whole before it is used (a second
     * try with a new session must not add programmes twice); null when the portal has none.
     */
    fun guide(portal: String, mac: String, userAgent: String?, box: String?, hours: Int): List<Pair<String, app.tiviate.core.stalker.StalkerGuideEntry>>? =
        call(portal, mac, userAgent, box, "type=itv&action=get_epg_info&period=$hours") { StalkerJson.guide(it)?.takeIf { g -> g.isNotEmpty() } }

    fun categories(portal: String, mac: String, userAgent: String?, box: String?, type: String): Map<String, String> =
        runCatching { call(portal, mac, userAgent, box, "type=$type&action=get_categories") { StalkerJson.genres(it).ifEmpty { null } } }.getOrNull().orEmpty()

    /**
     * Every film or series of [type] ("vod", "series"), page by page (GitHub #108), each page to [onPage]. Portals send
     * 14 a page: [maxPages] keeps a huge library from asking thousands of times. Returns how many came.
     * shortcut: at most [maxPages] pages a list (14 × 400 = 5,600 titles); load per group on demand if a provider has more.
     */
    fun titles(portal: String, mac: String, userAgent: String?, box: String?, type: String, maxPages: Int = 400, onPage: (List<StalkerVod>) -> Unit): Int {
        var count = 0
        var page = 1
        while (page <= maxPages) {
            val got = call(portal, mac, userAgent, box, "type=$type&action=get_ordered_list&category=*&genre=*&sortby=added&p=$page") { StalkerJson.vodPage(it) }
                ?: break
            if (got.items.isEmpty()) break
            onPage(got.items)
            count += got.items.size
            val per = got.perPage ?: got.items.size
            val total = got.total
            if (total != null && page * per >= total) break
            page++
        }
        return count
    }

    /**
     * A series' seasons. Portals that list series apart (type=series) give them by the series' id; older ones, which list
     * series among their films, the same way under type=vod.
     */
    fun seasons(portal: String, mac: String, userAgent: String?, box: String?, seriesId: String): List<StalkerSeason> {
        for (type in listOf("series", "vod")) {
            val found = runCatching {
                call(portal, mac, userAgent, box, "type=$type&action=get_ordered_list&movie_id=${enc(seriesId)}&season_id=0&episode_id=0&p=1") {
                    StalkerJson.seasons(it).ifEmpty { null }
                }
            }.getOrNull()
            if (!found.isNullOrEmpty()) return found
        }
        return emptyList()
    }

    /** A film's link, or an episode's ([episode]: its number in the season the command names). */
    fun vodLink(portal: String, mac: String, cmd: String, episode: Int?, userAgent: String?, box: String? = null): String? {
        val made = runCatching {
            call(portal, mac, userAgent, box, "type=vod&action=create_link&cmd=${enc(cmd)}&series=${episode ?: ""}&forced_storage=undefined&disable_ad=0&download=0") {
                StalkerJson.link(it)
            }
        }.getOrNull()
        app.tiviate.data.EventLog.note("Stalker", if (made != null) "film link on ${server(made)}: ${StalkerUrls.shape(made)}" else "no film link: create_link answered nothing")
        return made ?: StalkerUrls.streamUrl(cmd)?.takeUnless { "//localhost" in it }
    }

    /** The portal's day ("yyyy-MM-dd" in its time zone, as get_simple_data_table wants it) that [ms] falls on. */
    fun dayOf(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone(zone()) }.format(java.util.Date(ms))

    /**
     * The portal's own guide for the channel [channelId] on [day] (get_simple_data_table), every page of it (GitHub #142:
     * the archive's earlier days); empty when the portal has none or doesn't answer.
     */
    fun dayGuide(portal: String, mac: String, channelId: String, day: String, userAgent: String?, box: String? = null): List<app.tiviate.core.stalker.StalkerProgramme> {
        val out = ArrayList<app.tiviate.core.stalker.StalkerProgramme>()
        var page = 1
        while (page <= 12) {
            val got = runCatching {
                call(portal, mac, userAgent, box, "type=epg&action=get_simple_data_table&ch_id=${enc(channelId)}&date=$day&p=$page") { StalkerJson.programmes(it) }
            }.getOrNull() ?: break
            out += got.items
            val total = got.total
            if (got.items.isEmpty() || total == null || page * (got.perPage ?: got.items.size) >= total) break
            page++
        }
        return out
    }

    /**
     * An archive link (GitHub #111): the portal's own guide for the channel [channelId] that day gives the programme's id,
     * and tv_archive's create_link the link for it. [startSec] is the programme's start in the guide Tiviate shows; the
     * portal's may differ by a few minutes.
     */
    fun archiveLink(portal: String, mac: String, channelId: String, startSec: Long, userAgent: String?, box: String? = null): String? {
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone(zone()) }
            .format(java.util.Date(startSec * 1000))
        var programme: app.tiviate.core.stalker.StalkerProgramme? = null
        var page = 1
        while (programme == null && page <= 12) {
            val got = runCatching {
                call(portal, mac, userAgent, box, "type=epg&action=get_simple_data_table&ch_id=${enc(channelId)}&date=$day&p=$page") { StalkerJson.programmes(it) }
            }.getOrNull() ?: break
            programme = got.items.minByOrNull { kotlin.math.abs(it.startSec - startSec) }?.takeIf { kotlin.math.abs(it.startSec - startSec) <= 15 * 60 || startSec in it.startSec until it.stopSec }
            val total = got.total
            if (got.items.isEmpty() || total == null || page * (got.perPage ?: got.items.size) >= total) break
            page++
        }
        val id = programme?.id ?: run {
            app.tiviate.data.EventLog.note("Stalker", "archive: the portal's guide has no programme at that time for channel $channelId")
            return null
        }
        val made = runCatching {
            call(portal, mac, userAgent, box, "type=tv_archive&action=create_link&cmd=${enc("auto /media/$id.mpg")}&series=&forced_storage=&disable_ad=0&download=0") {
                StalkerJson.link(it)
            }
        }.getOrNull()
        app.tiviate.data.EventLog.note("Stalker", if (made != null) "archive link on ${server(made)}: ${StalkerUrls.shape(made)}" else "no archive link: tv_archive's create_link answered nothing")
        return made
    }

    private fun server(link: String): String = runCatching { java.net.URI(link).let { "${it.host}:${if (it.port > 0) it.port else 80}" } }.getOrDefault("?")

    /**
     * [query] with the session's token; when the answer reads as nothing (an expired token), once more after a new handshake.
     * [must]: a portal that works has an answer to this, so one that still gives nothing gets the box's whole profile, once.
     */
    private fun <T> call(portal: String, mac: String, userAgent: String?, box: String?, query: String, must: Boolean = false, read: (BufferedSource) -> T?): T? {
        val key = key(portal, mac, box)
        val kept = sessions[key] != null
        val first = session(portal, mac, userAgent, box, fresh = false)
        try {
            get(first.endpoint, query, portal, mac, userAgent, first.token, read)?.let { return it }
        } catch (e: IOException) {
            if (!kept) throw e // GitHub #142: some portals refuse yesterday's token with an HTTP error, not with an answer
        }
        val again = session(portal, mac, userAgent, box, fresh = true)
        get(again.endpoint, query, portal, mac, userAgent, again.token, read)?.let { return it }
        if (!must || !wantsWhole.add(key)) return null
        val whole = session(portal, mac, userAgent, box, fresh = true)
        return get(whole.endpoint, query, portal, mac, userAgent, whole.token, read)
            ?.also { app.tiviate.data.EventLog.note("Stalker", "the portal answered after a box's whole profile") }
    }

    private fun key(portal: String, mac: String, box: String?) = "$portal|$mac|${box.orEmpty()}"

    /**
     * A channel's link was refused: a session older than [olderThanMs] is given up, so the next link comes with a new
     * handshake (GitHub #142: "one day no problem, next day the portal stops"). A younger one stays: a recording may use it.
     */
    fun renew(portal: String, mac: String, box: String?, olderThanMs: Long = 3_600_000) {
        val key = key(portal, mac, box)
        val s = sessions[key] ?: return
        if (System.currentTimeMillis() - s.madeAt >= olderThanMs && sessions.remove(key, s)) app.tiviate.data.EventLog.note("Stalker", "the link was refused: a new handshake with the portal")
    }

    private fun session(portal: String, mac: String, userAgent: String?, box: String?, fresh: Boolean): Session {
        val key = key(portal, mac, box)
        if (!fresh) sessions[key]?.let { return it }
        var reached = false
        for (endpoint in StalkerUrls.endpoints(portal)) {
            val (token, random) = try {
                get(endpoint, "type=stb&action=handshake&token=", portal, mac, userAgent, null) { StalkerJson.handshake(it) }.also { reached = true }
            } catch (e: IOException) {
                null
            } ?: continue
            // Most portals only accept the token once the box has sent its profile.
            fun profile(query: String) = runCatching { get(endpoint, query + StalkerBox.query(box), portal, mac, userAgent, token) { StalkerJson.profile(it) } }.getOrNull()
            // A box sends it before it logs in too, and says then that it is the first time (auth_second_step).
            var said = if (key in wantsWhole) profile(wholeProfile(mac, box, random, first = true)) else null
            // GitHub #109: portals with a login and password take them right after the handshake, with the token.
            StalkerBox.credentials(box)?.let { (login, password) ->
                // Only a plain "no" stops here: a portal without do_auth answers something else and is used as before.
                val refused = runCatching {
                    get(endpoint, "type=stb&action=do_auth&login=${enc(login)}&password=${enc(password)}", portal, mac, userAgent, token) {
                        REFUSED.containsMatchIn(it.readUtf8())
                    }
                }.getOrNull() == true
                if (refused) throw SyncException("The portal didn't accept this username and password. Check the ones your provider gave you.")
            }
            if (key !in wantsWhole) said = profile(PROFILE)
            else if (StalkerBox.credentials(box) != null) said = profile(wholeProfile(mac, box, random, first = false))
            return Session(endpoint, token, said).also { sessions[key] = it }
        }
        throw SyncException(
            if (reached) "The portal didn't accept this MAC address. Check the MAC your provider registered."
            else "Couldn't reach the portal. Check its address (for example http://provider.example:8080/c/).",
        )
    }

    /** The profile as a box's own portal page sends it: with its versions, the time and who it is. */
    private fun wholeProfile(mac: String, box: String?, random: String?, first: Boolean): String {
        val (serial, device) = StalkerBox.decode(box)
        val about = org.json.JSONObject().put("mac", mac).put("sn", serial).put("model", "MAG250").put("type", "STB").put("uid", device).put("random", random.orEmpty())
        return (if (first) PROFILE.replace("auth_second_step=1", "auth_second_step=0") else PROFILE) +
            "&ver=${enc(VERSION)}&timestamp=${System.currentTimeMillis() / 1000}&metrics=${enc(enc(about.toString()))}&hw_version_2="
    }

    private fun <T> get(endpoint: String, query: String, portal: String, mac: String, userAgent: String?, token: String?, read: (BufferedSource) -> T?): T? {
        val request = Request.Builder()
            .url("$endpoint?$query&JsHttpRequest=1-xml")
            .header("User-Agent", userAgent ?: MAG_AGENT)
            .header("X-User-Agent", "Model: MAG250; Link: WiFi")
            .header("Cookie", "mac=$mac; stb_lang=en; timezone=${zone()}")
            .header("Referer", portal.trim())
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return read(r.body.source())
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        const val MAG_AGENT = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"
        private const val PROFILE = "type=stb&action=get_profile&hd=1&num_banks=2&stb_type=MAG250&image_version=218&video_out=hdmi" +
            "&auth_second_step=1&hw_version=1.7-BD-00&not_valid_token=0&client_type=STB&api_signature=262&prehash=0"
        private const val VERSION = "ImageDescription: 0.2.18-r14-250; ImageDate: Fri Jan 15 15:20:44 EET 2016; PORTAL version: 5.6.1; " +
            "API Version: JS API version: 328; STB API version: 134; Player Engine version: 0x566"
        private val REFUSED = Regex("\"js\"\\s*:\\s*false")
    }
}

/**
 * The box's serial number and device ID, for portals that check them besides the MAC (Reddit: "many portals require it"),
 * and the portal's login and password where it has them (GitHub #109). Kept as "sn=…&device_id=…&login=…&password=…" in
 * the playlist's unused password column (no database migration).
 */
object StalkerBox {
    fun encode(serial: String, deviceId: String, login: String = "", password: String = ""): String? = listOfNotNull(
        serial.trim().ifEmpty { null }?.let { "sn=" + URLEncoder.encode(it, "UTF-8") },
        deviceId.trim().ifEmpty { null }?.let { "device_id=" + URLEncoder.encode(it, "UTF-8") },
        login.trim().ifEmpty { null }?.let { "login=" + URLEncoder.encode(it, "UTF-8") },
        password.ifEmpty { null }?.let { "password=" + URLEncoder.encode(it, "UTF-8") },
    ).joinToString("&").ifEmpty { null }

    private fun fields(saved: String?): Map<String, String> =
        saved.orEmpty().split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to java.net.URLDecoder.decode(it[1], "UTF-8") } }.toMap()

    /** The saved serial number and device ID ("" when not given). */
    fun decode(saved: String?): Pair<String, String> = fields(saved).let { it["sn"].orEmpty() to it["device_id"].orEmpty() }

    /** The saved login and password; null when the portal has no login. */
    fun credentials(saved: String?): Pair<String, String>? = fields(saved).let { f -> f["login"]?.let { it to f["password"].orEmpty() } }

    /** The profile's extra fields: a MAG box sends its device ID twice (device_id and device_id2). */
    fun query(saved: String?): String {
        val (sn, id) = decode(saved)
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return (if (sn.isEmpty()) "" else "&sn=${enc(sn)}") + (if (id.isEmpty()) "" else "&device_id=${enc(id)}&device_id2=${enc(id)}")
    }
}

/**
 * How a Stalker channel's link is stored: its playlist and the portal command, made into a playable link only at play
 * time ([resolve], set by AppGraph; the player calls it on its loading thread, so every reconnect gets a fresh link).
 */
object StalkerLinks {
    const val SCHEME = "stalker"

    /**
     * "stalker://12/live.m3u8?cmd=…&ch=…": the name tells the player it's HLS when the command shows it (else it finds out);
     * [channelId] (the portal's) is what its archive needs.
     */
    fun of(playlistId: Long, cmd: String, channelId: String? = null, tempLink: Boolean? = null): String =
        "$SCHEME://$playlistId/${if (hls(cmd)) "live.m3u8" else "live"}?cmd=" + URLEncoder.encode(cmd, "UTF-8") +
            (channelId?.let { "&ch=" + URLEncoder.encode(it, "UTF-8") } ?: "") +
            (tempLink?.let { "&tmp=" + if (it) "1" else "0" } ?: "")

    /** A film's link, or an episode's ([episode]: its number in the season the command names). GitHub #108. */
    fun vod(playlistId: Long, cmd: String, episode: Int? = null): String =
        "$SCHEME://$playlistId/${if (hls(cmd)) "vod.m3u8" else "vod"}?cmd=" + URLEncoder.encode(cmd, "UTF-8") + (episode?.let { "&series=$it" } ?: "")

    private fun hls(cmd: String) = StalkerUrls.streamUrl(cmd)?.substringBefore('?')?.endsWith(".m3u8") == true || "extension=m3u8" in cmd

    /** A stored link: its playlist, what it is ("live", "vod", "archive"), the command and what goes with it. */
    data class Link(val playlistId: Long, val kind: String, val cmd: String, val channelId: String?, val episode: Int?, val startSec: Long?, val tempLink: Boolean? = null)

    fun link(link: String): Link? {
        if (!link.startsWith("$SCHEME://")) return null
        val rest = link.removePrefix("$SCHEME://")
        val id = rest.substringBefore('/').toLongOrNull() ?: return null
        val kind = rest.substringAfter('/').substringBefore('?').substringBefore('.')
        val q = rest.substringAfter('?', "").split('&').mapNotNull { p ->
            p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to java.net.URLDecoder.decode(it[1], "UTF-8") }
        }.toMap()
        val cmd = q["cmd"]?.ifEmpty { null } ?: return null
        return Link(id, kind, cmd, q["ch"], q["series"]?.toIntOrNull(), q["start"]?.toLongOrNull(), q["tmp"]?.let { it == "1" })
    }

    /** The playlist id and the command of a stored link; null for any other link. */
    fun parse(link: String): Pair<Long, String>? = link(link)?.let { it.playlistId to it.cmd }

    @Volatile var resolve: (String) -> String? = { null }

    /** Playlists whose last link the portal's server refused: their session may have run out ([StalkerPortal.renew], at the next link). */
    val refused: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Tells the portal the box is still playing [link] (set by AppGraph); called off the main thread every 2 minutes. */
    @Volatile var stillHere: (String) -> Unit = { }

    /** The channel's own playable link in its command, or null when it's a placeholder ("ffrt http://localhost/ch/12_"). */
    fun ownLink(cmd: String): String? = StalkerUrls.streamUrl(cmd)?.takeUnless { url ->
        url.substringAfter("://").substringBefore('/').substringBefore(':').let { it.equals("localhost", true) || it == "127.0.0.1" }
    }

    // "Some Stalker portals work, some don't" (Reddit; report 305). A MAG box plays a channel's own link unless the portal
    // asks for create_link's (use_http_tmp_link / use_load_balancing); a portal that gives no answer gets create_link's,
    // as before. Whichever was first and failed before playing, the other is tried once for that channel; when it plays,
    // the whole portal starts with it. shortcut: learnt in memory for this run of the app; persist per playlist if reports show it.
    private val swapped: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val swapTried: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val swappedPlaylists: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Whether [l]'s live channel plays its own link (rather than create_link's) this time. */
    fun prefersOwn(l: Link): Boolean {
        if (l.kind != "live" || ownLink(l.cmd) == null) return false
        val boxWould = l.tempLink == false
        return boxWould != (l.cmd in swapped || l.playlistId in swappedPlaylists)
    }

    /** A live portal link failed before playing: true when the other kind of link is to be tried, once per channel. */
    fun failed(link: String): Boolean {
        val l = link(link)?.takeIf { it.kind == "live" && ownLink(it.cmd) != null } ?: return false
        if (l.cmd in swapped || l.playlistId in swappedPlaylists) {
            // The other one failed too: back to the first, and the portal no longer starts with the other.
            swappedPlaylists.remove(l.playlistId)
            swapped.remove(l.cmd)
            return false
        }
        if (!swapTried.add(l.cmd)) return false
        swapped += l.cmd
        return true
    }

    /** A live portal link played: when it was the other kind after the first failed, the whole portal starts with it. */
    fun played(link: String) {
        val l = link(link) ?: return
        if (l.cmd in swapped && swappedPlaylists.add(l.playlistId)) {
            app.tiviate.data.EventLog.note("Stalker", "the ${if (prefersOwn(l)) "channel's own" else "create_link"} link played where the other failed: this portal starts with it")
        }
    }

    /**
     * Headers a portal channel's stream goes out with, as a MAG box sends them: its model, the MAC cookie and the portal
     * as referrer (reports #135 #136: the stream server reset every connection that came without them; TiviMate played).
     */
    @Volatile var headers: (String) -> Map<String, String> = { emptyMap() }

    fun boxHeaders(portal: String, mac: String, zone: String = java.util.TimeZone.getDefault().id): Map<String, String> = mapOf(
        "X-User-Agent" to "Model: MAG250; Link: WiFi",
        "Cookie" to "mac=$mac; stb_lang=en; timezone=$zone",
        "Referer" to portal.trim(),
    )

    /**
     * The User-Agent a portal channel's stream wants when its playlist sets none: the MAG box's, the one the portal session
     * used (Reddit, r/Tiviate: channels loaded but wouldn't play; many portals' stream servers only serve MAG boxes).
     */
    fun userAgent(link: String): String? = if (link.startsWith("$SCHEME://")) StalkerPortal.MAG_AGENT else null
}

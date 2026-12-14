package app.tiviate.data.stalker

import app.tiviate.core.stalker.StalkerChannel
import app.tiviate.core.stalker.StalkerJson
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

    private class Session(val endpoint: String, val token: String)

    private val sessions = ConcurrentHashMap<String, Session>()

    /** The portal's groups and channels; throws [SyncException] with a reason the viewer can act on. [box]: see [StalkerBox]. */
    fun lineup(portal: String, mac: String, userAgent: String?, box: String? = null): Lineup {
        val channels = call(portal, mac, userAgent, box, "type=itv&action=get_all_channels") { StalkerJson.channels(it).ifEmpty { null } }
            ?: throw SyncException("The portal sent no channels for this MAC address. Check the MAC your provider registered.")
        val groups = runCatching { call(portal, mac, userAgent, box, "type=itv&action=get_genres") { StalkerJson.genres(it).ifEmpty { null } } }.getOrNull()
        return Lineup(groups.orEmpty(), channels)
    }

    /** A playable link for the portal command [cmd]: create_link's, else the command's own (when it isn't a placeholder). */
    fun link(portal: String, mac: String, cmd: String, userAgent: String?, box: String? = null): String? {
        val made = runCatching {
            call(portal, mac, userAgent, box, "type=itv&action=create_link&cmd=${enc(cmd)}&series=&forced_storage=undefined&disable_ad=0&download=0") {
                StalkerJson.link(it)
            }
        }.getOrNull()
        val own = StalkerUrls.streamUrl(cmd)?.takeUnless { "//localhost" in it }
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

    private fun server(link: String): String = runCatching { java.net.URI(link).let { "${it.host}:${if (it.port > 0) it.port else 80}" } }.getOrDefault("?")

    /** [query] with the session's token; when the answer reads as nothing (an expired token), once more after a new handshake. */
    private fun <T> call(portal: String, mac: String, userAgent: String?, box: String?, query: String, read: (BufferedSource) -> T?): T? {
        val first = session(portal, mac, userAgent, box, fresh = false)
        get(first.endpoint, query, portal, mac, userAgent, first.token, read)?.let { return it }
        val again = session(portal, mac, userAgent, box, fresh = true)
        return get(again.endpoint, query, portal, mac, userAgent, again.token, read)
    }

    private fun session(portal: String, mac: String, userAgent: String?, box: String?, fresh: Boolean): Session {
        val key = "$portal|$mac|${box.orEmpty()}"
        if (!fresh) sessions[key]?.let { return it }
        var reached = false
        for (endpoint in StalkerUrls.endpoints(portal)) {
            val token = try {
                get(endpoint, "type=stb&action=handshake&token=", portal, mac, userAgent, null) { StalkerJson.token(it) }.also { reached = true }
            } catch (e: IOException) {
                null
            } ?: continue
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
            // Most portals only accept the token once the box has sent its profile; the answer itself isn't needed.
            runCatching { get(endpoint, PROFILE + StalkerBox.query(box), portal, mac, userAgent, token) { } }
            return Session(endpoint, token).also { sessions[key] = it }
        }
        throw SyncException(
            if (reached) "The portal didn't accept this MAC address. Check the MAC your provider registered."
            else "Couldn't reach the portal. Check its address (for example http://provider.example:8080/c/).",
        )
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

    /** "stalker://12/live.m3u8?cmd=…": the name tells the player it's HLS when the command shows it (else it finds out). */
    fun of(playlistId: Long, cmd: String): String {
        val hls = StalkerUrls.streamUrl(cmd)?.substringBefore('?')?.endsWith(".m3u8") == true || "extension=m3u8" in cmd
        return "$SCHEME://$playlistId/${if (hls) "live.m3u8" else "live"}?cmd=" + URLEncoder.encode(cmd, "UTF-8")
    }

    /** The playlist id and the command of a stored link; null for any other link. */
    fun parse(link: String): Pair<Long, String>? {
        if (!link.startsWith("$SCHEME://")) return null
        val id = link.removePrefix("$SCHEME://").substringBefore('/').toLongOrNull() ?: return null
        val cmd = link.substringAfter("?cmd=", "").ifEmpty { return null }
        return id to java.net.URLDecoder.decode(cmd, "UTF-8")
    }

    @Volatile var resolve: (String) -> String? = { null }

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

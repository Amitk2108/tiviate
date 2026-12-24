package app.tiviate.core.catchup

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Archive ("catch-up") links for programmes that already aired. Covers the formats IPTV playlists use:
 * `catchup="default"` / `"append"` with a `catchup-source` template, `"shift"`, `"flussonic"`, and
 * `"xc"` (Xtream Codes timeshift, also used for Xtream accounts).
 */
object Catchup {

    /** How far back a channel that announces catch-up without `catchup-days` is assumed to reach. */
    const val DEFAULT_DAYS = 7

    /**
     * The type to work with: the announced one, or an auto probe when the playlist entry says nothing
     * about the archive and [guess] is on — many servers (Xtream, Flussonic, shift forms) keep one anyway.
     */
    fun effectiveType(type: String?, source: String?, guess: Boolean): String? =
        if ((type == null || type.isBlank()) && source.isNullOrBlank() && guess) "auto" else type

    /** Whether a programme from [startMs] to [endMs] can be watched from the archive. */
    fun available(type: String?, source: String?, days: Int?, startMs: Long, endMs: Long, nowMs: Long): Boolean {
        if (!supported(type, source) || endMs > nowMs) return false
        return startMs >= nowMs - reach(days)
    }

    /**
     * Discussion #184 (drnks1-rgb), #105 (RWKomov): whether the programme on air from [startMs] to [endMs] can play from its
     * start through the archive: it began a minute or more ago, inside the archive's reach.
     */
    fun fromStart(type: String?, source: String?, days: Int?, startMs: Long, endMs: Long, nowMs: Long): Boolean =
        supported(type, source) && endMs > nowMs && startMs in nowMs - reach(days)..nowMs - 60_000

    private fun reach(days: Int?) = (days?.takeIf { it > 0 } ?: DEFAULT_DAYS) * 86_400_000L

    /** Whether the channel's playlist entry describes an archive Tiviate can play. */
    fun supported(type: String?, source: String?): Boolean =
        type?.trim()?.lowercase() in setOf("xc", "shift", "flussonic", "flussonic-hls", "flussonic-ts", "fs", "auto", STALKER) || !source.isNullOrBlank()

    /**
     * The archive links for the programme from [startMs] to [endMs], best first (empty when the channel has
     * none): the player tries the next one when a link doesn't open.
     * [zone]: the Xtream server's time zone, as its timeshift links use the server's local time.
     * [local]: the clock for local-time templates (`${(b)yyyyMMddHHmmss}`, `{local:…}`): the device's, or the server's when known.
     */
    fun urls(
        type: String?, source: String?, liveUrl: String, startMs: Long, endMs: Long, nowMs: Long,
        zone: TimeZone = UTC, local: TimeZone = TimeZone.getDefault(),
    ): List<String> {
        if (!supported(type, source)) return emptyList()
        // A programme still on air ends "now" in its links, as Kodi does (discussion #184): the archive holds no more yet.
        val t = Times(startMs / 1000, minOf(endMs, nowMs) / 1000, nowMs / 1000)
        return when (val kind = type?.trim()?.lowercase()) {
            "xc" -> xtream(liveUrl, t, zone)
            STALKER -> listOfNotNull(stalker(liveUrl, t))
            // A whole archive link (often another host, GitHub #31) is what the provider means; the live link's form comes next.
            "shift" -> listOfNotNull(source?.takeIf { it.contains("://") }?.let { expand(it, t, local) }, shift(liveUrl, t))
            "auto" -> auto(liveUrl, t, zone, local)
            "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> flussonic(liveUrl, t, preferTs = kind == "flussonic-ts" || kind == "fs")
            "append" -> listOf(joinQuery(liveUrl, expand(source!!, t, local)))
            // "default" (or no type): the source is the whole link; a relative one is added to the stream link.
            else -> listOf(expand(source!!, t, local).let { if (it.contains("://")) it else joinQuery(liveUrl, it) })
        }
    }

    /** A Stalker portal channel's archive (GitHub #111): the portal makes the link at play time from the channel and start. */
    const val STALKER = "stalker"

    /** "stalker://12/live?cmd=…&ch=…" → "stalker://12/archive?cmd=…&ch=…&start=…&end=…"; null without the portal's channel id. */
    private fun stalker(liveUrl: String, t: Times): String? {
        if (!liveUrl.startsWith("stalker://") || "&ch=" !in liveUrl) return null
        val head = liveUrl.substringBefore('?')
        return head.substringBeforeLast('/') + "/archive?" + liveUrl.substringAfter('?') + "&start=${t.start}&end=${t.end}"
    }

    private class Times(val start: Long, val end: Long, val now: Long) {
        val duration get() = (end - start).coerceAtLeast(0)
    }

    /**
     * GitHub #103: "?a=1" added to a link that already has a query (a token) goes on with "&", not a second "?". Report #232:
     * "&offset=…" added to a link without one starts the query with "?" (manifest.mpd&offset=… was refused, HTTP 421).
     */
    private fun joinQuery(liveUrl: String, suffix: String) = when {
        suffix.startsWith("?") && '?' in liveUrl -> liveUrl + "&" + suffix.drop(1)
        suffix.startsWith("&") && '?' !in liveUrl -> liveUrl + "?" + suffix.drop(1)
        else -> liveUrl + suffix
    }

    /** The "shift" form most servers take: `?utc=<start>&lutc=<now>` on the live link. */
    private fun shift(liveUrl: String, t: Times) = liveUrl + (if ('?' in liveUrl) "&" else "?") + "utc=${t.start}&lutc=${t.now}"

    /**
     * Days of archive but no type (tvg-rec, timeshift): the link tells. Xtream links get Xtream's archive; links that
     * look like Flussonic get its forms, then the "shift" form; Huawei/ZTE's playseek leads on their links and ends the others
     * (the player tries them in turn).
     */
    private fun auto(liveUrl: String, t: Times, zone: TimeZone, local: TimeZone): List<String> {
        val file = liveUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
        val flussonic = file == "mpegts" || file in setOf("index.m3u8", "mono.m3u8", "video.m3u8")
        // Huawei/ZTE platforms (most China IPTV lists, PR #36): the live link plus playseek, in server-local time. It leads only
        // on their links: Xtream and Flussonic servers ignore a query they don't know and would play live instead.
        val playseek = liveUrl + (if ('?' in liveUrl) "&" else "?") + "playseek=" + ymdhms(t.start, local) + "-" + ymdhms(t.end, local)
        val huawei = HUAWEI_PATH.containsMatchIn(liveUrl.substringBefore('?'))
        // Many Huawei servers keep the archive under /TVOD/ where the live stream is /PLTV/: that form comes next.
        val tvod = PLTV.replaceFirst(playseek, "/TVOD/").takeIf { huawei && it != playseek }
        val usual = xtream(liveUrl, t, zone) + (if (flussonic) flussonic(liveUrl, t, preferTs = file == "mpegts") else emptyList()) + shift(liveUrl, t)
        // EDEM (GitHub #47) answers any file name in the channel's folder with live TV: its own ?utc= form must lead.
        if (EDEM_PATH.containsMatchIn(liveUrl.substringBefore('?'))) return listOf(shift(liveUrl, t)) + usual.dropLast(1) + playseek
        return if (huawei) listOfNotNull(playseek, tvod) + usual else usual + playseek
    }

    private val HUAWEI_PATH = Regex("/(?:PLTV|TVOD)/", RegexOption.IGNORE_CASE)
    private val PLTV = Regex("/PLTV/", RegexOption.IGNORE_CASE)
    private val EDEM_PATH = Regex("""/iptv/[^/]+/\d+/index\.m3u8$""")

    /** The playseek stamp the Huawei/ZTE servers want: four digits a piece, in the server's own clock. */
    private fun ymdhms(sec: Long, zone: TimeZone): String = format(sec, "YmdHMS", zone)

    private val XTREAM_LIVE = Regex("""^(https?://[^/]+)/(?:live/)?([^/]+)/([^/]+)/(\d+)(?:\.\w+)?(?:\?.*)?$""")

    /**
     * `http://host/live/user/pass/123.ts` → `http://host/timeshift/user/pass/<minutes>/<Y-m-d:H-M>/123.ts`, then the same as
     * HLS and the older `streaming/timeshift.php` form, which some panels answer instead. Empty for a link of another shape.
     */
    private fun xtream(liveUrl: String, t: Times, zone: TimeZone): List<String> {
        val m = XTREAM_LIVE.find(liveUrl) ?: return emptyList()
        val (base, user, pass, id) = m.destructured
        val minutes = (t.duration + 59) / 60
        val start = format(t.start, "Y-m-d:H-M", zone)
        val path = "$base/timeshift/$user/$pass/$minutes/$start/$id"
        return listOf("$path.ts", "$path.m3u8", "$base/streaming/timeshift.php?username=$user&password=$pass&stream=$id&start=$start&duration=$minutes")
    }

    /**
     * Flussonic. Servers differ by version and by the shape of the live link, so every form they use is offered:
     * `…/index.m3u8` → `archive-<start>-<duration>.m3u8` and the older names; `…/mono.m3u8` keeps its track;
     * `…/mpegts` → `timeshift_abs-<start>.ts`. Any other link: its last part is the output's name, or the
     * stream itself.
     */
    private fun flussonic(liveUrl: String, t: Times, preferTs: Boolean): List<String> {
        val query = liveUrl.substringAfter('?', "").let { if (it.isEmpty()) "" else "?$it" }
        val path = liveUrl.substringBefore('?').trimEnd('/')
        val dir = path.substringBeforeLast('/')
        val file = path.substringAfterLast('/')
        val span = "${t.start}-${t.duration}"
        val ago = t.now - t.start
        fun hls(base: String) = listOf("archive-$span", "index-$span", "timeshift_abs-${t.start}", "timeshift_rel-$ago").map { "$base/$it.m3u8" }
        fun ts(base: String) = listOf("$base/timeshift_abs-${t.start}.ts", "$base/archive-$span.ts", "$base/archive-$span.m3u8")
        val track = file.removeSuffix(".m3u8")
        val links = when {
            file == "mpegts" || file.endsWith(".ts") -> ts(dir)
            file == "index.m3u8" -> hls(dir)
            file.endsWith(".m3u8") -> listOf("$dir/$track-$span.m3u8", "$dir/archive-$span.m3u8", "$dir/$track-timeshift_rel-$ago.m3u8")
            else -> listOfNotNull(dir.takeIf { '/' in it.substringAfter("://") }, path).flatMap { if (preferTs) ts(it) else hls(it) }
        }
        return links.map { it + query }
    }

    private val PLACEHOLDER = Regex("""\$?\{([A-Za-z-]+)(?::([^}]*))?\}""")

    /** TiviMate / OTT Navigator form: `${(b)yyyyMMddHHmmss}` start, `(e)` end, `(n)` now, as Java date patterns in local time. */
    private val LOCAL_PATTERN = Regex("""\$\{\(([ben])\)([^}]*)\}""")

    /** Fills a `catchup-source` template ({utc}, {utcend}, {lutc}, {duration}, {Y}{m}{d}{H}{M}{S}, ${start}, …). */
    private fun expand(template: String, t: Times, local: TimeZone): String = PLACEHOLDER.replace(localTimes(template, t, local)) { m ->
        val name = m.groupValues[1]
        val arg = m.groupValues[2]
        val divisor = arg.toLongOrNull()?.takeIf { it > 0 }
        fun time(sec: Long) = if (arg.isNotEmpty() && divisor == null) format(sec, arg, UTC) else sec.toString()
        when (name) {
            "utc", "start", "timestamp-start" -> time(t.start)
            "utcend", "end" -> time(t.end)
            "lutc", "now", "timestamp" -> time(t.now)
            // Local time, for archives that read the box's own clock (GitHub issue #21): {local:YmdHMS}, {localend:…}, {localnow:…}.
            "local", "localstart" -> format(t.start, arg.ifEmpty { "YmdHMS" }, local)
            "localend" -> format(t.end, arg.ifEmpty { "YmdHMS" }, local)
            "localnow" -> format(t.now, arg.ifEmpty { "YmdHMS" }, local)
            "duration" -> (t.duration / (divisor ?: 1)).toString()
            "offset" -> ((t.now - t.start) / (divisor ?: 1)).toString()
            "Y", "m", "d", "H", "M", "S" -> format(t.start, name, UTC)
            else -> m.value // unknown: left as written
        }
    }

    private fun localTimes(template: String, t: Times, local: TimeZone): String = LOCAL_PATTERN.replace(template) { m ->
        val sec = when (m.groupValues[1]) { "b" -> t.start; "e" -> t.end; else -> t.now }
        runCatching { java.text.SimpleDateFormat(m.groupValues[2], Locale.ROOT).apply { timeZone = local }.format(java.util.Date(sec * 1000)) }
            .getOrDefault(m.value) // not a date pattern: left as written
    }

    /** Formats epoch seconds with Y m d H M S letters (anything else is copied). */
    private fun format(sec: Long, pattern: String, zone: TimeZone): String {
        // java.util time, not java.time: Tiviate runs on Android 7, which has no java.time (GitHub #55).
        val d = Calendar.getInstance(zone, Locale.ROOT).apply { timeInMillis = sec * 1000 }
        fun two(field: Int, plus: Int = 0) = String.format(Locale.ROOT, "%02d", d.get(field) + plus)
        return buildString {
            for (c in pattern) append(
                when (c) {
                    'Y' -> String.format(Locale.ROOT, "%04d", d.get(Calendar.YEAR))
                    'm' -> two(Calendar.MONTH, 1)
                    'd' -> two(Calendar.DAY_OF_MONTH)
                    'H' -> two(Calendar.HOUR_OF_DAY)
                    'M' -> two(Calendar.MINUTE)
                    'S' -> two(Calendar.SECOND)
                    else -> c.toString()
                },
            )
        }
    }

    /** Coordinated universal time. */
    val UTC: TimeZone = TimeZone.getTimeZone("UTC")

    /** A playlist's time zone by its id ("Europe/Berlin"), or null when the id isn't one (java.util answers GMT then). */
    fun zone(id: String?): TimeZone? {
        val name = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return TimeZone.getTimeZone(name).takeIf { it.id != "GMT" || name.equals("GMT", ignoreCase = true) }
    }
}

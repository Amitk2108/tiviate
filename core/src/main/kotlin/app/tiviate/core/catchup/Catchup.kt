package app.tiviate.core.catchup

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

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
        val reach = (days?.takeIf { it > 0 } ?: DEFAULT_DAYS) * 86_400_000L
        return startMs >= nowMs - reach
    }

    /** Whether the channel's playlist entry describes an archive Tiviate can play. */
    fun supported(type: String?, source: String?): Boolean =
        type?.trim()?.lowercase() in setOf("xc", "shift", "flussonic", "flussonic-hls", "flussonic-ts", "fs", "auto") || !source.isNullOrBlank()

    /**
     * The archive links for the programme from [startMs] to [endMs], best first (empty when the channel has
     * none): the player tries the next one when a link doesn't open.
     * [zone]: the Xtream server's time zone, as its timeshift links use the server's local time.
     * [local]: the clock for local-time templates (`${(b)yyyyMMddHHmmss}`, `{local:…}`): the device's, or the server's when known.
     */
    fun urls(
        type: String?, source: String?, liveUrl: String, startMs: Long, endMs: Long, nowMs: Long,
        zone: ZoneId = ZoneOffset.UTC, local: ZoneId = ZoneId.systemDefault(),
    ): List<String> {
        if (!supported(type, source)) return emptyList()
        val t = Times(startMs / 1000, endMs / 1000, nowMs / 1000)
        return when (val kind = type?.trim()?.lowercase()) {
            "xc" -> listOfNotNull(xtream(liveUrl, t, zone))
            // A whole archive link (often another host, GitHub #31) is what the provider means; the live link's form comes next.
            "shift" -> listOfNotNull(source?.takeIf { it.contains("://") }?.let { expand(it, t, local) }, shift(liveUrl, t))
            "auto" -> auto(liveUrl, t, zone, local)
            "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> flussonic(liveUrl, t, preferTs = kind == "flussonic-ts" || kind == "fs")
            "append" -> listOf(liveUrl + expand(source!!, t, local))
            // "default" (or no type): the source is the whole link; a relative one is added to the stream link.
            else -> listOf(expand(source!!, t, local).let { if (it.contains("://")) it else liveUrl + it })
        }
    }

    private class Times(val start: Long, val end: Long, val now: Long) {
        val duration get() = (end - start).coerceAtLeast(0)
    }

    /** The "shift" form most servers take: `?utc=<start>&lutc=<now>` on the live link. */
    private fun shift(liveUrl: String, t: Times) = liveUrl + (if ('?' in liveUrl) "&" else "?") + "utc=${t.start}&lutc=${t.now}"

    /**
     * Days of archive but no type (tvg-rec, timeshift): the link tells. Xtream links get Xtream's archive; links that
     * look like Flussonic get its forms, then the "shift" form; Huawei/ZTE's playseek leads on their links and ends the others
     * (the player tries them in turn).
     */
    private fun auto(liveUrl: String, t: Times, zone: ZoneId, local: ZoneId): List<String> {
        val file = liveUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
        val flussonic = file == "mpegts" || file in setOf("index.m3u8", "mono.m3u8", "video.m3u8")
        // Huawei/ZTE platforms (most China IPTV lists, PR #36): the live link plus playseek, in server-local time. It leads only
        // on their links: Xtream and Flussonic servers ignore a query they don't know and would play live instead.
        val playseek = liveUrl + (if ('?' in liveUrl) "&" else "?") + "playseek=" + ymdhms(t.start, local) + "-" + ymdhms(t.end, local)
        val huawei = HUAWEI_PATH.containsMatchIn(liveUrl.substringBefore('?'))
        val usual = listOfNotNull(xtream(liveUrl, t, zone)) + (if (flussonic) flussonic(liveUrl, t, preferTs = file == "mpegts") else emptyList()) + shift(liveUrl, t)
        // EDEM (GitHub #47) answers any file name in the channel's folder with live TV: its own ?utc= form must lead.
        if (EDEM_PATH.containsMatchIn(liveUrl.substringBefore('?'))) return listOf(shift(liveUrl, t)) + usual.dropLast(1) + playseek
        return if (huawei) listOf(playseek) + usual else usual + playseek
    }

    private val HUAWEI_PATH = Regex("/(?:PLTV|TVOD)/", RegexOption.IGNORE_CASE)
    private val EDEM_PATH = Regex("""/iptv/[^/]+/\d+/index\.m3u8$""")

    /** The playseek stamp the Huawei/ZTE servers want: four digits a piece, in the server's own clock. */
    private fun ymdhms(sec: Long, zone: ZoneId): String {
        val v = Instant.ofEpochSecond(sec).atZone(zone)
        return String.format(Locale.ROOT, "%04d%02d%02d%02d%02d%02d", v.year, v.monthValue, v.dayOfMonth, v.hour, v.minute, v.second)
    }

    private val XTREAM_LIVE = Regex("""^(https?://[^/]+)/(?:live/)?([^/]+)/([^/]+)/(\d+)(?:\.\w+)?(?:\?.*)?$""")

    /** `http://host/live/user/pass/123.ts` → `http://host/timeshift/user/pass/<minutes>/<Y-m-d:H-M>/123.ts`. */
    private fun xtream(liveUrl: String, t: Times, zone: ZoneId): String? {
        val m = XTREAM_LIVE.find(liveUrl) ?: return null
        val (base, user, pass, id) = m.destructured
        val minutes = (t.duration + 59) / 60
        val start = format(t.start, "Y-m-d:H-M", zone)
        return "$base/timeshift/$user/$pass/$minutes/$start/$id.ts"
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
    private fun expand(template: String, t: Times, local: ZoneId): String = PLACEHOLDER.replace(localTimes(template, t, local)) { m ->
        val name = m.groupValues[1]
        val arg = m.groupValues[2]
        val divisor = arg.toLongOrNull()?.takeIf { it > 0 }
        fun time(sec: Long) = if (arg.isNotEmpty() && divisor == null) format(sec, arg, ZoneOffset.UTC) else sec.toString()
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
            "Y", "m", "d", "H", "M", "S" -> format(t.start, name, ZoneOffset.UTC)
            else -> m.value // unknown: left as written
        }
    }

    private fun localTimes(template: String, t: Times, local: ZoneId): String = LOCAL_PATTERN.replace(template) { m ->
        val sec = when (m.groupValues[1]) { "b" -> t.start; "e" -> t.end; else -> t.now }
        runCatching { java.time.format.DateTimeFormatter.ofPattern(m.groupValues[2]).format(Instant.ofEpochSecond(sec).atZone(local)) }
            .getOrDefault(m.value) // not a date pattern: left as written
    }

    /** Formats epoch seconds with Y m d H M S letters (anything else is copied). */
    private fun format(sec: Long, pattern: String, zone: ZoneId): String {
        val d = Instant.ofEpochSecond(sec).atZone(zone)
        return buildString {
            for (c in pattern) append(
                when (c) {
                    'Y' -> d.year.toString()
                    'm' -> String.format(Locale.ROOT, "%02d", d.monthValue)
                    'd' -> String.format(Locale.ROOT, "%02d", d.dayOfMonth)
                    'H' -> String.format(Locale.ROOT, "%02d", d.hour)
                    'M' -> String.format(Locale.ROOT, "%02d", d.minute)
                    'S' -> String.format(Locale.ROOT, "%02d", d.second)
                    else -> c.toString()
                },
            )
        }
    }
}

package app.tiviate.data.record

import app.tiviate.data.stalker.StalkerLinks
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.coroutineContext

/** Just enough of HLS to record a live stream: pick the best variant, then follow its segments. */
internal object Hls {
    data class Segment(val sequence: Long, val uri: String, val durationMs: Long = 0, val discontinuity: Boolean = false)
    /** A variant or an EXT-X-MEDIA rendition: its list and its tag line. */
    data class Rendition(val uri: String, val tag: String)
    data class Media(
        val segments: List<Segment>, val targetDurationMs: Long, val ended: Boolean, val init: String?, val encrypted: Boolean,
        /** How far from the live end the server wants players to stay, when it says. */
        val holdBackMs: Long? = null,
    ) {
        /** fMP4 segments (with an init section) make an .mp4 file; MPEG-TS segments a .ts file. */
        val extension: String get() = if (init != null) "mp4" else "ts"
    }

    fun isPlaylist(text: String) = text.trimStart().startsWith("#EXTM3U")
    fun isMaster(text: String) = text.contains("#EXT-X-STREAM-INF")

    /** The sound in lists of its own (an audio EXT-X-MEDIA with a URI): the variant's segments alone have none. */
    fun separateAudio(text: String) = text.lineSequence().map { it.trim() }.any { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO") && it.contains("URI=") }

    /** The variant with the highest BANDWIDTH (the first one when none says). */
    fun bestVariant(text: String, base: String): String? = best(text, base)?.uri

    fun best(text: String, base: String): Rendition? {
        var best: Rendition? = null
        var bestRate = -1L
        var pending: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-STREAM-INF") -> pending = line
                line.isEmpty() || line.startsWith("#") -> Unit
                pending != null -> {
                    val rate = attribute(pending, "BANDWIDTH")?.toLongOrNull() ?: 0
                    if (rate > bestRate) { bestRate = rate; best = Rendition(resolve(base, line), pending) }
                    pending = null
                }
            }
        }
        return best
    }

    /** The lists of the [type] (AUDIO, SUBTITLES) [group] a variant names (each language, description…), each list once. */
    fun renditions(text: String, base: String, type: String, group: String): List<Rendition> = text.lineSequence().map { it.trim() }
        .filter { it.startsWith("#EXT-X-MEDIA:") && attribute(it, "TYPE") == type && attribute(it, "GROUP-ID") == group }
        .mapNotNull { tag -> attribute(tag, "URI")?.let { Rendition(resolve(base, it), tag) } }
        .distinctBy { it.uri }
        .toList()

    fun attribute(tag: String, name: String): String? =
        Regex("""[:,]$name=("[^"]*"|[^,]*)""").find(tag)?.groupValues?.get(1)?.removeSurrounding("\"")

    private fun withAttribute(tag: String, name: String, value: String): String =
        Regex("""([:,])$name=("[^"]*"|[^,]*)""").replace(tag) { "${it.groupValues[1]}$name=\"$value\"" }

    private fun withoutAttribute(tag: String, name: String): String =
        Regex("""([:,])$name=("[^"]*"|[^,]*),?""").replace(tag) { if (it.value.endsWith(',') || it.groupValues[1] == ":") it.groupValues[1] else "" }

    /**
     * The master list of a recording kept as a folder: [video] at [videoList], with its sound in [audio] and its
     * subtitles in [subtitles] (each rendition with its local list). Closed captions (inside the video) are kept too.
     */
    fun localMaster(
        master: String, video: Rendition, videoList: String, audio: List<Pair<Rendition, String>>, subtitles: List<Pair<Rendition, String>>,
    ): String = buildString {
        append("#EXTM3U\n")
        master.lineSequence().map { it.trim() }
            .filter { it.startsWith("#EXT-X-MEDIA:") && attribute(it, "TYPE") == "CLOSED-CAPTIONS" }
            .forEach { append(it).append('\n') }
        audio.forEach { (a, list) -> append(withAttribute(withAttribute(a.tag, "GROUP-ID", AUDIO_GROUP), "URI", list)).append('\n') }
        subtitles.forEach { (s, list) -> append(withAttribute(withAttribute(s.tag, "GROUP-ID", SUBTITLES_GROUP), "URI", list)).append('\n') }
        var tag = video.tag
        tag = if (audio.isEmpty()) withoutAttribute(tag, "AUDIO") else withAttribute(tag, "AUDIO", AUDIO_GROUP)
        tag = if (subtitles.isEmpty()) withoutAttribute(tag, "SUBTITLES") else withAttribute(tag, "SUBTITLES", SUBTITLES_GROUP)
        append(tag).append('\n')
        append(videoList).append('\n')
    }

    private const val AUDIO_GROUP = "audio"
    private const val SUBTITLES_GROUP = "subtitles"

    fun media(text: String, base: String): Media {
        var sequence = 0L
        var target = 6_000L
        var ended = false
        var init: String? = null
        var encrypted = false
        var holdBack: Long? = null
        val segments = ArrayList<Segment>()
        var inSegment = false
        var duration = 0L
        var discontinuity = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line == "#EXT-X-DISCONTINUITY" -> discontinuity = true
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0
                line.startsWith("#EXT-X-TARGETDURATION:") -> target = ((line.substringAfter(':').trim().toDoubleOrNull() ?: 6.0) * 1000).toLong()
                line.startsWith("#EXT-X-ENDLIST") -> ended = true
                line.startsWith("#EXT-X-SERVER-CONTROL:") -> holdBack = attribute(line, "HOLD-BACK")?.toDoubleOrNull()?.let { (it * 1000).toLong() }
                line.startsWith("#EXT-X-MAP:") -> init = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)?.let { resolve(base, it) }
                line.startsWith("#EXT-X-KEY:") -> encrypted = !line.contains("METHOD=NONE")
                line.startsWith("#EXTINF") -> {
                    inSegment = true
                    duration = ((line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0) * 1000).toLong()
                }
                line.isEmpty() || line.startsWith("#") -> Unit
                inSegment -> {
                    segments += Segment(sequence + segments.size, resolve(base, line), duration, discontinuity)
                    inSegment = false
                    discontinuity = false
                }
            }
        }
        return Media(segments, target, ended, init, encrypted, holdBack)
    }

    /** The sequence of the segment from which [media] reaches [reachMs] back from its live end. */
    fun startOf(media: Media, reachMs: Long): Long {
        var covered = 0L
        for (s in media.segments.asReversed()) {
            covered += s.durationMs
            if (covered >= reachMs) return s.sequence
        }
        return media.segments.firstOrNull()?.sequence ?: 0
    }

    /**
     * One numbering for a live list. Two servers behind one address can number the same segments differently (reports 662,
     * 710: some were played twice and others never), and some lists don't count on at all. A segment listed before keeps
     * the number it had then, and the rest are counted from it.
     */
    class Numbering {
        private val known = LinkedHashMap<String, Long>()
        private var shift = 0L
        /** The last list was a new one (its encoder restarted): its numbers fell far back and nothing in it was listed before. */
        var startedOver = false
            private set

        /** What to add to the numbers of a list of the segments [uris], the first one numbered [first]. [onward]: where a list that started over goes on (null: at its own numbers). */
        fun shift(first: Long, uris: List<String>, onward: Long? = null): Long {
            val names = uris.map { it.substringBefore('?').substringAfterLast('/') }
            // Names that are all alike (told apart by what follows the "?") say nothing: the list's own numbers then.
            val apart = names.size > 1 && names.toSet().size == names.size
            val moved = if (apart) names.mapIndexedNotNull { i, name -> known[name]?.let { it - first - i } } else emptyList()
            startedOver = moved.isEmpty() && onward != null && first + shift + 2 * names.size < onward
            // Names used in turn (seg0 to seg9, then seg0 again) come back with other numbers too, next to some that agree.
            if (moved.isNotEmpty() && shift !in moved) shift = moved.last() else if (startedOver) shift = onward!! - first
            if (apart) names.forEachIndexed { i, name -> known.remove(name); known[name] = first + i + shift }
            while (known.size > MAX_KNOWN) known.remove(known.keys.first())
            return shift
        }

        private companion object {
            const val MAX_KNOWN = 500
        }
    }

    /** Follows a live list as it is read again and again: [fresh] gives the segments that are new in it, each once. */
    class Follower {
        private val numbering = Numbering()
        /** The number of the last segment given; set before the first list, it says where to start. */
        var last = -1L

        fun fresh(media: Media): List<Segment> {
            val first = media.segments.firstOrNull()?.sequence ?: return emptyList()
            val shift = numbering.shift(first, media.segments.map { it.uri }, onward = if (last >= 0) last + 1 else null)
            val fresh = media.segments.map { it.copy(sequence = it.sequence + shift) }.filter { it.sequence > last }.toMutableList()
            if (fresh.isEmpty()) return fresh
            if (numbering.startedOver) fresh[0] = fresh[0].copy(discontinuity = true)
            last = fresh.last().sequence
            return fresh
        }
    }

    fun resolve(base: String, ref: String): String = runCatching { URI(base).resolve(ref.replace(" ", "%20")).toString() }.getOrDefault(ref)
}

/**
 * Saves a live stream to a file until [record]'s end time: a plain (MPEG-TS) stream as it arrives, or an
 * HLS playlist segment by segment. A dropped connection is reopened; the file then simply goes on.
 */
class StreamRecorder(
    private val http: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /** The size of each part of a plain stream kept as a folder ([record]'s folder); tests use small ones. */
    private val partBytes: Long = PART_BYTES,
) {
    /**
     * Records [url] until [untilMs]. [open] creates the file once the format is known ("ts" or "mp4");
     * an HLS stream whose sound comes in lists of its own is kept as a folder instead: [openMaster] gives its master
     * list's file, in a new folder of its own. [onProgress] gets the bytes written so far. Returns the bytes written.
     * [folder] (a FAT32 drive, whose files stop at 4 GB, discussion #180): every recording is kept as a folder, HLS
     * segment by segment and a plain stream in parts, each with a list that plays it as one recording.
     * [fromMs]: the time the recording is wanted from. A live HLS list can hold hours for rewinding (issue #185): it is
     * recorded from near its live end, or from further back when [fromMs] has passed (the box was off, or the run was cut short).
     */
    suspend fun record(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        untilMs: Long,
        open: (extension: String) -> OutputStream,
        openMaster: () -> File,
        onProgress: (Long) -> Unit = {},
        folder: Boolean = false,
        fromMs: Long = clock(),
    ): Long = withContext(Dispatchers.IO) {
        // Report 533: the server closed the first connection without an answer and the recording ended at 0 MB.
        var tries = 0
        var opened: Response? = null
        while (opened == null) {
            opened = try {
                get(url, userAgent, headers)
            } catch (e: IOException) {
                if (e.message?.startsWith("HTTP ") == true || ++tries > START_RETRIES || clock() >= untilMs) throw e
                pause(RETRY_MS)
                null
            }
        }
        val first: Response = opened
        val source = first.body.source()
        source.request(16)
        val head = source.buffer.snapshot(minOf(16L, source.buffer.size).toInt()).utf8()
        val hls = url.substringBefore('?').endsWith(".m3u8") || first.header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true) || Hls.isPlaylist(head)
        if (hls) {
            // Report 435: a server that sends each viewer on to a session address; its lists' links are relative to that one.
            val text = first.use { it.body.string() }
            recordHls(first.request.url.toString(), text, userAgent, headers, untilMs, open, openMaster, onProgress, folder, fromMs)
        } else {
            recordPlain(url, first, userAgent, headers, untilMs, if (folder) Parts(openMaster(), partBytes, clock) else OneFile(open), onProgress)
        }
    }

    /** Where a plain stream's bytes go: one file, or [Parts]. */
    private interface Sink : java.io.Closeable {
        fun write(bytes: ByteArray, count: Int)
    }

    private class OneFile(private val open: (String) -> OutputStream) : Sink {
        private var out: OutputStream? = null
        override fun write(bytes: ByteArray, count: Int) = (out ?: open("ts").also { out = it }).write(bytes, 0, count)
        override fun close() { out?.close() }
    }

    /**
     * Discussion #180: a plain stream in [master]'s folder as parts of at most [size] bytes (cut between 188-byte MPEG-TS
     * packets, so each part goes on where the last stopped), with a list that plays them as one recording. A part's length
     * in the list is the time it took to record, as the stream arrives live.
     */
    private class Parts(private val master: File, size: Long, private val clock: () -> Long) : Sink {
        private val dir = master.parentFile ?: throw IOException("No folder for the recording")
        private val cut = (size / TS_PACKET).coerceAtLeast(1) * TS_PACKET
        private val done = ArrayList<Pair<String, Double>>()
        private var out: OutputStream? = null
        private var written = 0L
        private var startedAt = 0L

        override fun write(bytes: ByteArray, count: Int) {
            var from = 0
            while (from < count) {
                val o = out ?: File(dir, "${done.size}.ts").outputStream().buffered(256 * 1024).also { out = it; written = 0; startedAt = clock() }
                val n = minOf((count - from).toLong(), cut - written).toInt()
                o.write(bytes, from, n)
                written += n
                from += n
                if (written >= cut) endPart()
            }
        }

        private fun endPart() {
            val o = out ?: return
            o.close()
            out = null
            done += "${done.size}.ts" to (clock() - startedAt).coerceAtLeast(1) / 1000.0
            writeList(ended = false)
        }

        private fun writeList(ended: Boolean) {
            val target = kotlin.math.ceil(done.maxOfOrNull { it.second } ?: 1.0).toLong().coerceAtLeast(1)
            master.writeText(
                buildString {
                    append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:").append(target).append("\n#EXT-X-MEDIA-SEQUENCE:0\n")
                    append("#EXT-X-PLAYLIST-TYPE:").append(if (ended) "VOD" else "EVENT").append('\n')
                    done.forEach { (name, sec) -> append(String.format(Locale.US, "#EXTINF:%.3f,\n", sec)).append(name).append('\n') }
                    if (ended) append("#EXT-X-ENDLIST\n")
                },
            )
        }

        override fun close() {
            endPart()
            writeList(ended = true)
        }
    }

    /**
     * Saves a film or an episode whole (Downloads, 0.7.4): a file to its end, going on where a dropped connection
     * stopped (or from the start again when the server can't), or an HLS playlist to its last segment.
     * [open] is called again when the file has to start over; [openMaster] as in [record]. Returns the bytes written.
     * A programme from the archive (#105, Denio-7) passes [untilMs], as some archive links never end (a timeshift that
     * goes on live), and [plainExtension] "ts", as its links (timeshift.php…) don't name the file type.
     */
    suspend fun download(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        open: (extension: String) -> OutputStream,
        openMaster: () -> File,
        onProgress: (Long) -> Unit = {},
        untilMs: Long = Long.MAX_VALUE,
        plainExtension: String? = null,
    ): Long = withContext(Dispatchers.IO) {
        val first = get(url, userAgent, headers)
        val source = first.body.source()
        source.request(16)
        val head = source.buffer.snapshot(minOf(16L, source.buffer.size).toInt()).utf8()
        val hls = url.substringBefore('?').endsWith(".m3u8") || first.header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true) || Hls.isPlaylist(head)
        if (hls) {
            val text = first.use { it.body.string() }
            recordHls(first.request.url.toString(), text, userAgent, headers, untilMs, open, openMaster, onProgress) // a film's playlist ends
        } else {
            downloadPlain(url, first, userAgent, headers, open, onProgress, untilMs, plainExtension)
        }
    }

    private suspend fun downloadPlain(
        url: String, first: Response, userAgent: String, headers: Map<String, String>,
        open: (String) -> OutputStream, onProgress: (Long) -> Unit, untilMs: Long = Long.MAX_VALUE, plainExtension: String? = null,
    ): Long {
        val ext = plainExtension ?: url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it in FILE_TYPES } ?: "mp4"
        val size = first.body.contentLength() // -1 when the server doesn't say
        var out = open(ext)
        var total = 0L
        var response: Response? = first
        var failures = 0
        val buffer = ByteArray(64 * 1024)
        try {
            while (true) {
                coroutineContext.ensureActive()
                val r = response ?: runCatching { get(url, userAgent, headers + ("Range" to "bytes=$total-")) }.getOrNull()
                response = null
                if (r != null) {
                    // Asked for the rest but sent it all: the file starts over.
                    if (total > 0 && r.code != 206) {
                        out.close()
                        out = open(ext)
                        total = 0
                    }
                    var ended = false
                    val before = total
                    try {
                        val input = r.body.byteStream()
                        while (true) {
                            coroutineContext.ensureActive()
                            if (clock() >= untilMs) return total // an archive link that never ends: its time is up
                            val n = input.read(buffer)
                            if (n < 0) { ended = true; break }
                            out.write(buffer, 0, n)
                            total += n
                            onProgress(total)
                        }
                    } catch (e: IOException) {
                        // Connection dropped: asked again for the rest below.
                    } finally {
                        r.close()
                    }
                    if (ended && (size < 0 || total >= size)) return total
                    if (total - before > RESET_AFTER_BYTES) failures = 0 // it was working: only drops in a row count
                }
                if (++failures > MAX_FAILURES) throw IOException("The download kept stopping")
                if (clock() >= untilMs) return total
                pause(RETRY_MS)
            }
        } finally {
            out.close()
        }
    }

    private suspend fun recordPlain(
        url: String, first: Response, userAgent: String, headers: Map<String, String>, untilMs: Long,
        out: Sink, onProgress: (Long) -> Unit,
    ): Long {
        var total = 0L
        var response: Response? = first
        var failures = 0
        val buffer = ByteArray(64 * 1024)
        try {
            while (clock() < untilMs) {
                coroutineContext.ensureActive()
                val r = response ?: runCatching { get(url, userAgent, headers) }.getOrNull()
                response = null
                var got = 0L
                if (r != null) {
                    try {
                        val input = r.body.byteStream()
                        while (clock() < untilMs) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            out.write(buffer, n)
                            total += n
                            got += n
                            onProgress(total)
                        }
                    } catch (e: IOException) {
                        // Connection dropped: reopened below.
                    } finally {
                        r.close()
                    }
                }
                if (clock() >= untilMs) break
                failures = if (got > RESET_AFTER_BYTES) 1 else failures + 1
                if (failures > MAX_FAILURES) throw IOException("The stream kept stopping")
                pause(RETRY_MS)
            }
        } finally {
            out.close()
        }
        return total
    }

    private suspend fun recordHls(
        url: String, firstText: String, userAgent: String, headers: Map<String, String>, untilMs: Long,
        open: (String) -> OutputStream, openMaster: () -> File, onProgress: (Long) -> Unit, folder: Boolean = false,
        fromMs: Long? = null, // null: all the list holds (a download)
    ): Long {
        var playlistUrl = url
        // Where the list last came from, after the server's redirects: its relative links are resolved against it (report
        // 435), as the player does; the list itself is asked for at its own address again, as the player asks for it.
        var base = url
        var text = firstText
        // Discussion #180: on a FAT32 drive a media list (no variants) is kept as a folder too, under a master list of one.
        if (folder && !Hls.isMaster(text)) {
            val tag = "#EXT-X-STREAM-INF:BANDWIDTH=1"
            return recordHlsFolder("#EXTM3U\n$tag\n$url\n", Hls.Rendition(url, tag), emptyList(), emptyList(), userAgent, headers, untilMs, openMaster, onProgress, fromMs)
        }
        if (Hls.isMaster(text)) {
            val variant = Hls.best(text, url) ?: throw IOException("The stream has no playable variant")
            // TOX3 reports (Go3 Sport HD): taken from the video variant alone, the recording had no sound. Its sound
            // lists (and subtitle lists) are kept next to it in a folder, with a master list of their own.
            val audio = Hls.attribute(variant.tag, "AUDIO")?.let { Hls.renditions(text, url, "AUDIO", it) }.orEmpty()
            val subtitles = Hls.attribute(variant.tag, "SUBTITLES")?.let { Hls.renditions(text, url, "SUBTITLES", it) }.orEmpty()
            if (folder || audio.isNotEmpty() || subtitles.isNotEmpty()) {
                return recordHlsFolder(text, variant, audio, subtitles, userAgent, headers, untilMs, openMaster, onProgress, fromMs)
            }
            playlistUrl = variant.uri
            fetch(playlistUrl, userAgent, headers).let { base = it.url; text = it.text }
        }
        var out: OutputStream? = null
        var total = 0L
        val live = Hls.Follower()
        var failures = 0
        try {
            while (true) {
                coroutineContext.ensureActive()
                val media = Hls.media(text, base)
                if (media.encrypted) throw IOException("This stream is encrypted and can't be recorded")
                if (fromMs != null && live.last < 0 && !media.ended) live.last = Hls.startOf(media, behind(media, fromMs)) - 1
                val o = out ?: open(media.extension).also { o -> out = o; media.init?.let { total += copy(it, userAgent, headers, o) } }
                for (segment in live.fresh(media)) {
                    if (clock() >= untilMs) return total
                    total += runCatching { copy(segment.uri, userAgent, headers, o) }.getOrElse { 0L }
                    onProgress(total)
                }
                if (media.ended || clock() >= untilMs) return total
                pause((media.targetDurationMs / 2).coerceIn(1_000, 6_000))
                text = try {
                    fetch(playlistUrl, userAgent, headers).also { failures = 0; base = it.url }.text
                } catch (e: IOException) {
                    if (++failures > MAX_FAILURES) throw e
                    text
                }
            }
        } finally {
            out?.close()
        }
    }

    private fun copy(url: String, userAgent: String, headers: Map<String, String>, out: OutputStream): Long =
        get(url, userAgent, headers).use { r -> r.body.byteStream().copyTo(out) }

    /** One list of a recording kept as a folder (the picture, or one language's sound or subtitles), saved into [dir]. */
    private class Track(val url: String, val dir: File, val subtitles: Boolean = false) {
        var text = ""
        /** Where [text] came from after redirects: its links are relative to it (report 435). */
        var base = url
        val live = Hls.Follower()
        var count = 0
        var failures = 0
        var ended = false
        var targetMs = 6_000L
        var list: java.io.Writer? = null
    }

    /**
     * Picture, sound and subtitles from lists of their own: each list's segments go to a folder of its own with a
     * local list, all under a master list the player reads like the provider's. The lists end (EXT-X-ENDLIST) once it stops.
     */
    private suspend fun recordHlsFolder(
        master: String, variant: Hls.Rendition, audio: List<Hls.Rendition>, subtitles: List<Hls.Rendition>,
        userAgent: String, headers: Map<String, String>, untilMs: Long, openMaster: () -> File, onProgress: (Long) -> Unit,
        fromMs: Long?,
    ): Long {
        val masterFile = openMaster()
        val root = masterFile.parentFile ?: throw IOException("No folder for the recording")
        val audioDirs = audio.indices.map { "audio$it" }
        // Subtitles are extra: a list that doesn't load is left out, and picture and sound record as before (review of #178).
        val subtitleLists = subtitles.mapNotNull { s -> try { s to fetch(s.uri, userAgent, headers) } catch (e: IOException) { null } }
        val subtitleDirs = subtitleLists.indices.map { "subtitles$it" }
        val tracks = listOf(Track(variant.uri, File(root, "video"))) +
            audio.zip(audioDirs) { a, dir -> Track(a.uri, File(root, dir)) } +
            subtitleLists.zip(subtitleDirs) { (s, got), dir -> Track(s.uri, File(root, dir), subtitles = true).also { it.text = got.text; it.base = got.url } }
        tracks.forEach { t -> if (!t.subtitles) fetch(t.url, userAgent, headers).let { t.text = it.text; t.base = it.url } }

        // Live windows of different lengths: each list starts as far back as the shortest one reaches (and no further
        // than the recording is wanted from), so the sound starts with the picture.
        // Subtitle lists don't shorten it (they may reach less far): they follow it.
        val medias = tracks.map { Hls.media(it.text, it.base) }
        val shortest = tracks.zip(medias).filterNot { (t, m) -> t.subtitles || m.ended }.minOfOrNull { (_, m) -> m.segments.sumOf { it.durationMs } }
        val reach = if (shortest == null || fromMs == null || medias[0].ended) shortest else minOf(shortest, pictureReach(medias[0], fromMs))
        if (reach != null) tracks.zip(medias).forEach { (t, m) -> if (!m.ended) t.live.last = Hls.startOf(m, reach) - 1 }

        tracks.forEach { it.dir.mkdirs() }
        masterFile.writeText(
            Hls.localMaster(master, variant, "video/$LIST", audio.zip(audioDirs) { a, dir -> a to "$dir/$LIST" }, subtitleLists.zip(subtitleDirs) { (s, _), dir -> s to "$dir/$LIST" }),
        )

        var total = 0L
        try {
            while (true) {
                coroutineContext.ensureActive()
                for (t in tracks) {
                    if (t.ended) continue
                    val media = Hls.media(t.text, t.base)
                    if (media.encrypted) throw IOException("This stream is encrypted and can't be recorded")
                    t.targetMs = media.targetDurationMs
                    val list = t.list ?: run {
                        media.init?.let { total += save(it, File(t.dir, "init.mp4"), userAgent, headers) }
                        File(t.dir, LIST).bufferedWriter().also { w ->
                            w.append("#EXTM3U\n#EXT-X-VERSION:").append(if (media.init != null) "6" else "3").append('\n')
                            w.append("#EXT-X-TARGETDURATION:").append(((media.targetDurationMs + 999) / 1000).toString()).append('\n')
                            w.append("#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:EVENT\n")
                            if (media.init != null) w.append("#EXT-X-MAP:URI=\"init.mp4\"\n")
                            t.list = w
                        }
                    }
                    for (segment in t.live.fresh(media)) {
                        if (clock() >= untilMs) return total
                        val name = "${t.count}.${segmentType(segment.uri, media.init != null, t.subtitles)}"
                        val file = File(t.dir, name)
                        val bytes = runCatching { save(segment.uri, file, userAgent, headers) }.getOrElse { file.delete(); 0L }
                        if (bytes == 0L) continue
                        // Marked as the provider marks it, so the lists keep counting their breaks alike.
                        if (segment.discontinuity && t.count > 0) list.append("#EXT-X-DISCONTINUITY\n")
                        list.append(String.format(Locale.US, "#EXTINF:%.3f,\n", segment.durationMs / 1000.0)).append(name).append('\n')
                        list.flush()
                        t.count++
                        total += bytes
                        onProgress(total)
                    }
                    t.ended = media.ended
                }
                if (tracks.all { it.ended } || clock() >= untilMs) return total
                pause((tracks.minOf { it.targetMs } / 2).coerceIn(1_000, 6_000))
                for (t in tracks) {
                    if (t.ended) continue
                    t.text = try {
                        fetch(t.url, userAgent, headers).also { t.failures = 0; t.base = it.url }.text
                    } catch (e: IOException) {
                        // A subtitle list gone for good ends there; the recording goes on without it.
                        if (++t.failures > MAX_FAILURES) { if (t.subtitles) t.ended = true else throw e }
                        t.text
                    }
                }
            }
        } finally {
            tracks.forEach { t -> t.list?.let { runCatching { it.append("#EXT-X-ENDLIST\n"); it.close() } } }
        }
    }

    /**
     * How far back from its live end a [media] is recorded that is wanted from [fromMs] on: to that time, counted by the
     * segments' lengths (so it needs no dates in the list), but at least to where a player joins, by the HLS standard
     * three target durations when the server doesn't say.
     */
    private fun behind(media: Hls.Media, fromMs: Long): Long = maxOf(media.holdBackMs ?: (3 * media.targetDurationMs), clock() - fromMs)

    /**
     * How far back the lists of a folder start, by its [picture]: to the middle of the picture's first segment, as sound
     * segments a few milliseconds shorter than the picture's would otherwise start one earlier.
     */
    private fun pictureReach(picture: Hls.Media, fromMs: Long): Long {
        val first = Hls.startOf(picture, behind(picture, fromMs))
        val kept = picture.segments.filter { it.sequence >= first }
        return kept.sumOf { it.durationMs } - (kept.firstOrNull()?.durationMs ?: 0) / 2
    }

    private fun segmentType(uri: String, fmp4: Boolean, subtitles: Boolean): String =
        uri.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it in SEGMENT_TYPES }
            ?: when {
                fmp4 -> "m4s"
                subtitles -> "vtt"
                else -> "ts"
            }

    private fun save(url: String, file: File, userAgent: String, headers: Map<String, String>): Long =
        file.outputStream().use { copy(url, userAgent, headers, it) }

    /** A list's text and the address it really came from, after the server's redirects. */
    private class Fetched(val url: String, val text: String)

    private fun fetch(url: String, userAgent: String, headers: Map<String, String>): Fetched =
        get(url, userAgent, headers).use { Fetched(it.request.url.toString(), it.body.string()) }

    private fun get(url: String, userAgent: String, headers: Map<String, String>): Response {
        // Report 594: a Stalker channel's link is only its name; the portal gives the real one, a new one for each connection.
        val link = if (!url.startsWith(StalkerLinks.SCHEME + "://")) url else StalkerLinks.resolve(url) ?: throw IOException("The portal gave no link")
        val request = Request.Builder().url(link).header("User-Agent", userAgent).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val response = http.newCall(request).execute()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("HTTP ${response.code}")
        }
        return response
    }

    companion object {
        /** Each list's own file in a recording kept as a folder (the master list too). */
        const val LIST = "index.m3u8"
        /** A film's own file type, kept for the saved file; anything else is saved as .mp4. */
        private val FILE_TYPES = setOf("mp4", "mkv", "avi", "ts", "mov", "m4v", "webm", "flv", "wmv", "mpg", "mpeg")
        /** A segment's own type, kept for its file in a recording kept as a folder (the player tells the format by it). */
        private val SEGMENT_TYPES = setOf("ts", "aac", "ac3", "ec3", "mp3", "m4s", "mp4", "m4a", "m4v", "cmfv", "cmfa", "vtt", "webvtt", "cmft")
        private const val MAX_FAILURES = 8
        private const val START_RETRIES = 3
        /** Parts of a plain stream kept as a folder: well under FAT32's 4 GB, and small enough to seek in quickly. */
        const val PART_BYTES = 256L * 1024 * 1024
        private const val TS_PACKET = 188L
        private const val RETRY_MS = 3_000L
        /** A connection that delivered this much counts as working (the failure count starts again). */
        private const val RESET_AFTER_BYTES = 1_000_000L
    }
}

package app.tiviate.player

import app.tiviate.data.record.Hls
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Rewind live TV (Settings → Playback, off by default; a Tevium idea): Tiviate itself takes the live stream into
 * short segments on the device and the player plays them as a live HLS list, so the seek bar reaches back
 * [windowMs] on any channel. A plain MPEG-TS stream is cut at its keyframes ([TsSegmenter]); an HLS one has its
 * segments copied as they come. It is the one connection to the provider, as before. Encrypted HLS isn't buffered.
 */
class LiveBuffer(private val dir: File, http: OkHttpClient, val windowMs: Long) {
    /** A list whose address stops after some minutes goes on from the channel's link, as without Rewind (GitHub #238). */
    private val http = http.newBuilder().addInterceptor(LiveListInterceptor()).build()
    private class Segment(val sequence: Long, val file: File, val durationUs: Long, val discontinuity: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val segments = ArrayDeque<Segment>()
    private var nextSequence = 0L
    private var droppedDiscontinuities = 0
    private var init: String? = null
    private var newConnection = false
    private var job: Job? = null
    /**
     * Which start the buffer belongs to. Reports 540, 655: a stopped one was still inside a download and went on adding its
     * parts next to the new one's (2, 1, 3, 2, 4, 3…), so the channel jumped back and forth.
     */
    private val run = AtomicInteger()
    /** The request in progress: ended at once by [stop], as an account with one connection needs it back. */
    @Volatile private var call: Call? = null

    /** Still taking the stream in (false once it stopped for good: the engine then starts it again). */
    @Volatile var alive = false
        private set

    /** Starts taking [url] in; the local list once [READY] segments are there, or null when it can't (the channel then plays as usual). */
    suspend fun start(url: String, userAgent: String, headers: Map<String, String>): String? {
        stop()
        val mine = run.get()
        val room = withContext(Dispatchers.IO) {
            synchronized(lock) {
                segments.clear()
                nextSequence = 0
                droppedDiscontinuities = 0
                init = null
                newConnection = false
                dir.deleteRecursively()
                dir.mkdirs() && dir.usableSpace >= MIN_FREE
            }
        }
        if (!room || run.get() != mine) return null
        val ready = CompletableDeferred<Boolean>()
        alive = true
        job = scope.launch {
            try {
                fill(mine, url, userAgent, headers) { if (synchronized(lock) { segments.size } >= READY) ready.complete(true) }
            } catch (e: IOException) {
                // Can't be reached, or stopped for good.
            } finally {
                if (run.get() == mine) alive = false
                ready.complete(false)
            }
        }
        if (withTimeoutOrNull(START_TIMEOUT_MS) { ready.await() } != true) {
            if (run.get() == mine) stop()
            return null
        }
        return File(dir, PLAYLIST).toURI().toString()
    }

    /** Stops taking the stream in; [clear] also deletes what was kept. */
    fun stop() {
        run.incrementAndGet()
        call?.cancel()
        job?.cancel()
        job = null
        alive = false
    }

    /** Deleted in the background: half an hour of a channel is hundreds of files, and the screen stood still meanwhile. */
    fun clear() {
        stop()
        val mine = run.get()
        scope.launch { synchronized(lock) { if (run.get() == mine) dir.deleteRecursively() } }
    }

    private suspend fun fill(mine: Int, url: String, userAgent: String, headers: Map<String, String>, onAdded: () -> Unit) {
        val first = get(mine, url, userAgent, headers)
        val source = first.body.source()
        source.request(16)
        val head = source.buffer.snapshot(minOf(16L, source.buffer.size).toInt()).utf8()
        val claimsHls = url.substringBefore('?').endsWith(".m3u8") || first.header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true)
        // Report #178: a ".m3u8" link that streams video (TS packets start with 'G', 0x47) isn't a list; read as one it
        // grew to 272 MB and ran out of memory. A list is also never read past 2 MB.
        val hls = Hls.isPlaylist(head) || (claimsHls && !head.startsWith("G"))
        if (hls) fillHls(mine, first, userAgent, headers, onAdded) else fillPlain(mine, url, first, userAgent, headers, onAdded)
    }

    private fun playlistText(response: Response): String = response.use {
        val source = it.body.source()
        if (source.request(MAX_PLAYLIST_BYTES + 1)) throw java.io.IOException("Not a playlist: over 2 MB")
        source.buffer.readUtf8()
    }

    private suspend fun fillPlain(mine: Int, url: String, first: Response, userAgent: String, headers: Map<String, String>, onAdded: () -> Unit) {
        var response: Response? = first
        var failures = 0
        val bytes = ByteArray(64 * 1024)
        while (true) {
            coroutineContext.ensureActive()
            val r = response ?: runCatching { get(mine, url, userAgent, headers) }.getOrNull()
            response = null
            var got = 0L
            if (r != null) {
                // Each connection gets its own cutter: the stream's clock may start over, so the next segment says so.
                synchronized(lock) { newConnection = segments.isNotEmpty() }
                val segmenter = TsSegmenter(TARGET_US) { segment, us -> add(mine, "ts", us) { out -> segment.writeTo(out) }; onAdded() }
                try {
                    val input = r.body.byteStream()
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(bytes)
                        if (n < 0) break
                        segmenter.write(bytes, 0, n)
                        got += n
                    }
                } catch (e: IOException) {
                    // Dropped: opened again below.
                } finally {
                    r.close()
                }
            }
            failures = if (got > WORKING_BYTES) 1 else failures + 1
            if (failures > MAX_FAILURES) throw IOException("The channel kept stopping")
            delay(RETRY_MS)
        }
    }

    private suspend fun fillHls(mine: Int, first: Response, userAgent: String, headers: Map<String, String>, onAdded: () -> Unit) {
        // Links in a list are relative to where it came from after the server's redirects (as when recording, report 435):
        // taken from the channel's own link every part failed, and the picture came only after the whole wait below.
        var playlistUrl = first.request.url.toString()
        var base = playlistUrl
        var text = playlistText(first)
        if (Hls.isMaster(text)) {
            // TOX3 reports (Go3 Sport HD): kept without its separate sound, the channel played silent with no language
            // to pick. Such a channel plays as usual, without Rewind.
            if (Hls.separateAudio(text)) throw IOException("Separate audio isn't kept")
            playlistUrl = Hls.bestVariant(text, base) ?: throw IOException("No variant")
            get(mine, playlistUrl, userAgent, headers).let { base = it.request.url.toString(); text = playlistText(it) }
        }
        val live = Hls.Follower()
        var broken = false
        var failures = 0
        while (true) {
            coroutineContext.ensureActive()
            val media = Hls.media(text, base)
            if (media.encrypted) throw IOException("Encrypted streams aren't kept")
            // A list can hold hours to go back in (issue #185): the buffer starts near its live end, not at its start.
            if (live.last < 0 && !media.ended) live.last = Hls.startOf(media, maxOf(JOIN_MS, 3 * media.targetDurationMs)) - 1
            media.init?.let { uri ->
                if (init == null) {
                    val data = get(mine, uri, userAgent, headers).use { it.body.bytes() }
                    synchronized(lock) { ensureCurrent(mine); File(dir, "init.mp4").writeBytes(data); init = "init.mp4" }
                }
            }
            val fresh = live.fresh(media)
            for (s in fresh) {
                val data = part(mine, s.uri, userAgent, headers)
                if (data == null) { broken = true; continue }
                // A part that couldn't be had leaves a gap: the player is told, as it is of the channel's own breaks.
                add(mine, if (media.init != null) "m4s" else "ts", s.durationMs * 1000, broken || s.discontinuity) { out -> out.write(data) }
                broken = false
                onAdded()
            }
            if (fresh.isNotEmpty() && synchronized(lock) { segments.isEmpty() }) throw IOException("None of its parts could be had")
            if (media.ended) return
            delay((media.targetDurationMs / 2).coerceIn(1_000, 6_000))
            text = try {
                get(mine, playlistUrl, userAgent, headers).let { base = it.request.url.toString(); playlistText(it) }.also { failures = 0 }
            } catch (e: IOException) {
                if (++failures > MAX_FAILURES) throw e
                text
            }
        }
    }

    /** A part of the list, asked for twice; null when it can't be had. */
    private suspend fun part(mine: Int, uri: String, userAgent: String, headers: Map<String, String>): ByteArray? {
        repeat(2) {
            coroutineContext.ensureActive()
            try {
                return get(mine, uri, userAgent, headers).use { it.body.bytes() }
            } catch (e: IOException) {
                // Once more, then without it.
            }
        }
        return null
    }

    /** Ends a start that was stopped (or followed by another) while it was busy. */
    private fun ensureCurrent(mine: Int) {
        if (run.get() != mine) throw CancellationException("The buffer has another start")
    }

    /** A new segment; the oldest go once the rest still fill the window (or while storage runs short); then the list. */
    private fun add(mine: Int, extension: String, durationUs: Long, discontinuity: Boolean = false, write: (java.io.OutputStream) -> Unit) = synchronized(lock) {
        ensureCurrent(mine)
        val sequence = nextSequence++
        val file = File(dir, "seg_$sequence.$extension").apply { outputStream().use(write) }
        segments.addLast(Segment(sequence, file, durationUs, newConnection || (discontinuity && segments.isNotEmpty())))
        newConnection = false
        var total = segments.sumOf { it.durationUs }
        while (segments.size > READY && (total - segments.first().durationUs >= windowMs * 1000 || dir.usableSpace < RESERVE)) {
            val old = segments.removeFirst()
            total -= old.durationUs
            if (old.discontinuity) droppedDiscontinuities++
            old.file.delete()
        }
        writePlaylist()
    }

    private fun writePlaylist() {
        val target = maxOf(1, segments.maxOf { Math.ceil(it.durationUs / 1e6).toInt() })
        val text = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:").append(if (init != null) 6 else 3).append('\n')
            append("#EXT-X-TARGETDURATION:").append(target).append('\n')
            append("#EXT-X-MEDIA-SEQUENCE:").append(segments.first().sequence).append('\n')
            append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(droppedDiscontinuities).append('\n')
            init?.let { append("#EXT-X-MAP:URI=\"").append(it).append("\"\n") }
            for (s in segments) {
                if (s.discontinuity) append("#EXT-X-DISCONTINUITY\n")
                append(String.format(Locale.US, "#EXTINF:%.3f,\n", s.durationUs / 1e6)).append(s.file.name).append('\n')
            }
        }
        // Replaced whole, so the player never reads half a list.
        val tmp = File(dir, "$PLAYLIST.tmp").apply { writeText(text) }
        val list = File(dir, PLAYLIST)
        if (!tmp.renameTo(list)) { list.delete(); tmp.renameTo(list) }
    }

    private fun get(mine: Int, url: String, userAgent: String, headers: Map<String, String>): Response {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val asked = http.newCall(request)
        ensureCurrent(mine)
        call = asked
        val response = asked.execute()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("HTTP ${response.code}")
        }
        return response
    }

    companion object {
        /** One for every buffer: one with another window (Settings) takes over the same folder. */
        private val lock = Any()
        private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
        const val PLAYLIST = "live.m3u8"
        /** Segments before the player starts. */
        private const val READY = 2
        private const val TARGET_US = 2_000_000L
        private const val START_TIMEOUT_MS = 20_000L
        /** How far from its live end a list is taken in from at the start. */
        private const val JOIN_MS = 60_000L
        private const val MAX_FAILURES = 8
        private const val RETRY_MS = 3_000L
        private const val WORKING_BYTES = 1_000_000L
        /** Not started with less free; the oldest go early below [RESERVE]. */
        private const val MIN_FREE = 300L * 1024 * 1024
        private const val RESERVE = 200L * 1024 * 1024
    }
}

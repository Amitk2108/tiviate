package app.tiviate.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import app.tiviate.data.record.Hls
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Reports 278, 279, 330: HLS channels whose MPEG-TS segments carry two sound tracks while their list names none. Media3's
 * HLS player keeps one sound track per segment stream; read as one TS stream, like a .ts link, every sound PID is a track
 * (FFmpeg-based players such as VLC and Kodi read them so). This serves the list's segments one after another: a live list
 * from near its end, asking for the list again about every target duration and adding only segments it hasn't served;
 * a list with EXT-X-ENDLIST to its last segment. A list it can't serve so (fMP4, encrypted, sound in lists of its own, byte
 * ranges, segments that aren't MPEG-TS) is refused with a [ParserException], which the player doesn't retry.
 * Breaks (EXT-X-DISCONTINUITY) pass through as they would in a .ts link: the player meets the clock jump as it comes.
 */
@OptIn(UnstableApi::class)
internal class HlsAsTsDataSource(
    private val upstream: DataSource,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : DataSource {
    private var uri: Uri? = null
    private var listUrl = ""
    private var targetMs = 0L
    private var ended = false
    private val queue = ArrayDeque<Hls.Segment>()
    /** The sequence of the last segment queued: a list asked for again adds only the ones after it. */
    private var last = -1L
    private var refreshedAt = 0L
    private var grew = true
    private var failures = 0
    private var reading = false
    /** The first segment's sync byte, read in [open] to make sure the segments are MPEG-TS, still to hand on. */
    private var syncPending = false

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        var (text, url) = fetch(dataSpec.uri.toString())
        if (Hls.isMaster(text)) {
            if (Hls.separateAudio(text)) throw refused("its sound comes in lists of its own")
            val variant = Hls.bestVariant(text, url) ?: throw refused("no variant")
            fetch(variant).let { (t, u) -> text = t; url = u }
        }
        if (!Hls.isPlaylist(text)) throw refused("not an HLS list")
        val media = Hls.media(text, url)
        when {
            media.init != null -> throw refused("fMP4 segments")
            media.encrypted -> throw refused("encrypted segments")
            media.segments.isEmpty() -> throw refused("no segments")
            // Parts of one file: the list's parser here reads whole files, so each would be served whole.
            text.contains("#EXT-X-BYTERANGE") -> throw refused("byte-range segments")
        }
        listUrl = url
        // A live list starts where players join (HOLD-BACK, else three target durations from its end), an ended one at its start.
        last = (if (media.ended) media.segments.first().sequence else Hls.startOf(media, media.holdBackMs ?: (3 * media.targetDurationMs))) - 1
        add(media)
        val first = queue.removeFirst()
        upstream.open(DataSpec(Uri.parse(first.uri)))
        reading = true
        val probe = ByteArray(1)
        if (upstream.read(probe, 0, 1) != 1 || probe[0] != TS_SYNC) throw refused("segments that aren't MPEG-TS")
        syncPending = true
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (syncPending) {
            syncPending = false
            buffer[offset] = TS_SYNC
            return 1
        }
        while (true) {
            if (reading) {
                val n = upstream.read(buffer, offset, length)
                if (n != C.RESULT_END_OF_INPUT) return n
                upstream.close()
                reading = false
            }
            val segment = next() ?: return C.RESULT_END_OF_INPUT
            upstream.open(DataSpec(Uri.parse(segment.uri)))
            reading = true
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        queue.clear()
        reading = false
        syncPending = false
        upstream.close()
    }

    /** The next segment: a live list is asked for again until it has one; null once an ended list is served. */
    private fun next(): Hls.Segment? {
        while (queue.isEmpty()) {
            if (ended) return null
            // As HLS players do: a target duration after the list last grew, half that after it didn't.
            val wait = refreshedAt + (if (grew) targetMs else targetMs / 2) - now()
            if (wait > 0) {
                try {
                    sleep(wait)
                } catch (e: InterruptedException) {
                    throw InterruptedIOException("Stopped while waiting for the list")
                }
            }
            val text = try {
                fetch(listUrl).first.also { failures = 0 }
            } catch (e: IOException) {
                // A list that fails now and then is asked for again; one that keeps failing ends the stream as an error.
                if (e is InterruptedIOException || ++failures > MAX_FAILURES) throw e
                refreshedAt = now()
                grew = false
                continue
            }
            add(Hls.media(text, listUrl))
        }
        return queue.removeFirst()
    }

    private fun add(media: Hls.Media) {
        refreshedAt = now()
        targetMs = media.targetDurationMs
        ended = media.ended
        val fresh = media.segments.filter { it.sequence > last }
        grew = fresh.isNotEmpty()
        queue += fresh
        fresh.lastOrNull()?.let { last = it.sequence }
    }

    /** The list at [url], and where it came from after redirects (its segments' links are relative to that). */
    private fun fetch(url: String): Pair<String, String> {
        upstream.open(DataSpec(Uri.parse(url)))
        try {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = upstream.read(buffer, 0, buffer.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, n)
                // A link that sends a stream rather than a list would never end.
                if (out.size() > MAX_LIST_BYTES) throw refused("a list too long")
            }
            return out.toString(Charsets.UTF_8.name()) to (upstream.uri?.toString() ?: url)
        } finally {
            upstream.close()
        }
    }

    private fun refused(why: String) = ParserException.createForUnsupportedContainerFeature("Not read as one stream: $why")

    private companion object {
        const val TS_SYNC: Byte = 0x47
        const val MAX_FAILURES = 3
        const val MAX_LIST_BYTES = 2 * 1024 * 1024
    }
}

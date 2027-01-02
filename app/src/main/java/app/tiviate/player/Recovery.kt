package app.tiviate.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException

/**
 * How long a channel may load before it is started again. HLS and DASH come in pieces, each asked for by itself, and a list
 * that stops is found out by the player: with "after 5 s" a slow source never got to its first picture, and one whose next
 * piece came late began again and again (GitHub #230, reports 796 and 797).
 */
fun stuckLimitMs(settingSec: Int, inPieces: Boolean): Long = maxOf(settingSec * 1_000L, if (inPieces) 15_000L else 0L)

/** Exponential backoff for reconnecting a failed stream: 1, 2, 4, 8, 16 s, then give up. */
class RetryPolicy(private val delaysMs: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 16_000)) {
    fun nextDelay(attempt: Int): Long? = delaysMs.getOrNull(attempt)

    companion object {
        /**
         * Slower, longer schedule (~83 s) for "account busy" refusals: the stream is fine, another
         * session holds the account's only connection and usually frees it within a minute.
         */
        fun accountBusy() = RetryPolicy(listOf(3_000, 5_000, 8_000, 10_000, 12_000, 15_000, 15_000, 15_000))
    }
}

/**
 * Why a channel isn't playing, in words a viewer understands. Each issue carries its own retry
 * schedule: an account busy elsewhere is worth waiting for; a channel that's down at the provider is not.
 */
enum class PlaybackIssue(val title: String, val body: String, val retry: RetryPolicy, val longRetry: Boolean = false) {
    CHANNEL_UNAVAILABLE(
        "This channel isn't available right now",
        "Your provider couldn't start this channel. It is probably down at the provider's end — other channels should still play.",
        RetryPolicy(listOf(1_000, 3_000)),
    ),
    ACCOUNT_BUSY(
        "Your account is in use elsewhere",
        "Your provider allows a limited number of connections and another device is using it. Close the other player, then try again.",
        RetryPolicy.accountBusy(),
        longRetry = true,
    ),
    ACCESS_DENIED(
        "Your provider denied access",
        "Your subscription may have expired, or this channel isn't part of your package.",
        RetryPolicy(listOf(2_000)),
    ),
    NO_CONNECTION(
        "Can't reach the stream",
        "Check that this device is connected to the internet. Tiviate keeps trying automatically.",
        RetryPolicy(),
    ),
    UNSUPPORTED_FORMAT(
        "This device can't play this channel",
        "The channel uses a format this TV can't decode. Try opening it in another player.",
        RetryPolicy(emptyList()),
    ),
    DRM_REFUSED(
        "This channel's protection couldn't be unlocked",
        "The channel is protected (DRM) and its licence or keys weren't accepted. The keys in your playlist may be out of date, or this device doesn't support this protection.",
        RetryPolicy(emptyList()),
    ),
    UNKNOWN(
        "Playback stopped",
        "Something went wrong while playing this channel.",
        RetryPolicy(),
    ),
    ;

    companion object {
        /**
         * [played]: the stream had already shown its picture. Bytes it can't read then (an error page or cut-off data from
         * the server mid-stream, a busy account) are the provider's hiccup, not a format this device can't play: it was
         * playing that format a moment ago. Those reconnect (GitHub #217, reports 447, 449, 456).
         */
        fun classify(httpStatus: Int?, errorCode: Int, played: Boolean = false): PlaybackIssue = when {
            // Reports 589, 625: hours in, a damaged piece of Dolby sound read as a format with no name ("Sample MIME type is null").
            played && httpStatus == null && (errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) -> UNKNOWN
            errorCode in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED -> DRM_REFUSED
            httpStatus == 458 || httpStatus == 407 || httpStatus == 429 || httpStatus == 509 -> ACCOUNT_BUSY
            httpStatus == 401 || httpStatus == 403 -> ACCESS_DENIED
            httpStatus != null && httpStatus >= 400 -> CHANNEL_UNAVAILABLE
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> NO_CONNECTION
            // Reports 279, 438: Media3's own operations taking too long ("Detaching surface timed out" on slow boxes) are
            // no network trouble: the channel starts again at once, without "no connection".
            errorCode == PlaybackException.ERROR_CODE_TIMEOUT -> UNKNOWN
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> UNSUPPORTED_FORMAT
            else -> UNKNOWN
        }
    }
}

/**
 * Detects streams that are stuck: buffering for longer than [bufferingLimitMs], or "playing" while the
 * position hasn't moved for [frozenLimitMs] (a frozen picture). Fed once per second by the engine.
 */
class StallWatchdog(var bufferingLimitMs: Long = 20_000, private val frozenLimitMs: Long = 10_000) {
    private var bufferingSince: Long? = null
    private var lastPosition: Long = Long.MIN_VALUE
    private var lastAdvanceAt: Long? = null

    /** Returns true when the stream should be re-prepared. [arriving]: data came in since the last sample, too little to play yet. */
    fun onSample(nowMs: Long, isPlaying: Boolean, isBuffering: Boolean, positionMs: Long, arriving: Boolean = false): Boolean {
        if (isBuffering) {
            val since = bufferingSince ?: nowMs.also { bufferingSince = it }
            // GitHub #230 (restart after 5 s): each restart threw away the half-loaded piece, so the channel never filled up.
            if (nowMs - since >= bufferingLimitMs && !(arriving && nowMs - since < ARRIVING_LIMIT_MS)) return trigger()
        } else {
            bufferingSince = null
        }

        if (isPlaying) {
            if (positionMs != lastPosition || lastAdvanceAt == null) {
                lastPosition = positionMs
                lastAdvanceAt = nowMs
            } else if (nowMs - lastAdvanceAt!! >= frozenLimitMs) {
                return trigger()
            }
        } else if (!isBuffering) {
            lastAdvanceAt = null // paused: nothing to watch
        }
        return false
    }

    fun reset() {
        bufferingSince = null
        lastPosition = Long.MIN_VALUE
        lastAdvanceAt = null
    }

    private fun trigger(): Boolean {
        reset()
        return true
    }

    private companion object {
        /** A stream that is still arriving gets at least the usual 20 s, however short the viewer's restart time is. */
        const val ARRIVING_LIMIT_MS = 20_000L
    }
}

/**
 * The picture stopped while the sound plays on (Reddit and report #240, Google TV Streamer: the box's video decoder froze
 * live TV on every channel, the software one played it). The stall watchdog can't see it: the clock still moves.
 */
class FrozenPictureWatch(private val limitMs: Long = 6_000) {
    private var frames = -1L
    private var since = 0L
    private var position = 0L

    fun reset() { frames = -1L }

    /**
     * True when the decoder gave no picture for [limitMs] while playback moved on by about as much. [leftOut]: pictures it gave
     * that came too late or had no screen to go to. It works then, and another one changes nothing (report 499: 332 late).
     */
    fun onSample(nowMs: Long, playing: Boolean, framesShown: Long, positionMs: Long, leftOut: Long = 0): Boolean {
        val given = framesShown + leftOut
        if (!playing || given != frames) {
            frames = given
            since = nowMs
            position = positionMs
            return false
        }
        return nowMs - since >= limitMs && positionMs - position >= limitMs - 1_000
    }
}

/**
 * The decoder gave its pictures, and nearly all lay before the place playback started at (report 675: 248 of 249): the
 * stream's own times are wrong, and another decoder changes nothing.
 */
fun picturesBeforeStart(taken: Int, shown: Int, leftOut: Int): Boolean = taken >= 50 && shown <= 1 && leftOut * 10 >= taken * 9

/**
 * Reports 753 and 779 (recordings from an archive): the stream's second picture is due [gapMs] after its first, while the sound
 * goes on. The decoder is full and waits, as it should: started again, the same wait began again. Not for longer than a minute.
 */
fun nextPictureNotDue(shown: Int, gapMs: Long, playedMs: Long): Boolean = shown <= 1 && gapMs in 5_000L..60_000L && playedMs < gapMs + 6_000

/**
 * Report 874: a live stream's sound is stamped far behind its picture (a minute, say). All of it lies before the place playback
 * starts at and is left out, so nothing counts as loaded and the channel never starts, however often it is tried again.
 */
fun soundFarBehind(soundOut: Int, soundLeftOut: Int, loadedMs: Long): Boolean = soundOut == 0 && soundLeftOut >= 150 && loadedMs < 500

enum class StuckDecoder { PICTURE, SOUND }

/**
 * The decoder that holds a stream up which is downloaded but doesn't play, from what each was given and gave out; null when
 * neither does. In reports 526, 542, 545 and 561 both had given out nearly all they took in, so another decoder couldn't help.
 * [deviceSound]: the device's own Dolby, DTS or MP2 decoder plays the sound. The picture waits for the sound's clock, so one
 * stuck there stops both (kaczi99: "Prefer software video decoder" didn't help), and it goes first.
 */
fun stuckDecoder(pictureIn: Int, pictureOut: Int, soundIn: Int, soundOut: Int, deviceSound: Boolean): StuckDecoder? = when {
    soundIn > 0 && soundOut == 0 -> StuckDecoder.SOUND // report 500: the first picture was out and waited for the sound
    pictureOut > 1 -> null
    deviceSound -> StuckDecoder.SOUND
    pictureIn > 0 -> StuckDecoder.PICTURE
    else -> null
}

/**
 * A picture that jerks: the decoder's pictures come too late and are left out while the sound plays on (Reddit, ex58). Viewers
 * saw it and the log didn't. Two spans of [spanMs] in a row, playing without a stop, with a quarter of the pictures left out.
 */
class JerkWatch(private val spanMs: Long = 10_000) {
    private var since = -1L
    private var shown = 0L
    private var late = 0L
    private var bad = 0
    private var reported = false

    fun reset() { since = -1L; bad = 0; reported = false }

    /** The pictures shown and left out so far. True once for each channel that is opened. */
    fun onSample(nowMs: Long, playing: Boolean, shownNow: Long, lateNow: Long): Boolean {
        if (reported) return false
        // Waiting for data, paused, or a new decoder whose counts start again: a new span.
        if (!playing || since < 0 || shownNow < shown || lateNow < late) {
            since = if (playing) nowMs else -1L
            shown = shownNow; late = lateNow; bad = 0
            return false
        }
        if (nowMs - since < spanMs) return false
        val pictures = shownNow - shown + lateNow - late
        bad = if (pictures >= 100 && (lateNow - late) * 4 >= pictures) bad + 1 else 0
        since = nowMs; shown = shownNow; late = lateNow
        reported = bad >= 2
        return reported
    }
}

/**
 * Twenty bad seconds in a channel that otherwise plays well: 20 of 72 reports of a jerking picture were that, one of them
 * after seven hours with one picture in a thousand missing (737). Written in the log, not sent.
 */
fun oneBadMoment(shown: Int, late: Int): Boolean = late * 20L < shown

/**
 * GitHub #170 (Lenovo TB138FC, a 1080i50 TS channel): the tablet's video decoder handed its pictures back in the order they
 * were decoded, not the order they are shown, so the picture stuttered while VLC played it smoothly. Counts pictures that
 * come earlier in the stream than the one before (by under a second: a jump in the stream or a seek is more) within
 * [windowUs] of stream. Ordinary decoders give none.
 */
class OutOfOrderWatch(private val limit: Int = 20, private val windowUs: Long = 5_000_000) {
    private var lastUs = UNSET
    private var windowStartUs = UNSET
    private var back = 0
    private var reported = false
    /** The times given last, to see how many places too late a picture comes. */
    private val given = LongArray(MAX_PLACES) { UNSET }
    private var next = 0
    /** The most places a picture came too late: so many must be kept back to put them in order ([OrderedCodec]). */
    @Volatile var places = 0
        private set

    @Synchronized
    fun reset() {
        lastUs = UNSET
        windowStartUs = UNSET
        back = 0
        reported = false
        given.fill(UNSET)
        places = 0
    }

    /** The picture given out at [presentationTimeUs], shown or not. True once, when [limit] pictures came out of order within the window. */
    @Synchronized
    fun onFrame(presentationTimeUs: Long): Boolean {
        val last = lastUs
        lastUs = presentationTimeUs
        if (reported) return false
        if (windowStartUs == UNSET || presentationTimeUs - windowStartUs !in 0..windowUs) {
            windowStartUs = presentationTimeUs
            back = 0
        }
        if (last != UNSET && presentationTimeUs < last && last - presentationTimeUs < 1_000_000) {
            back++
            places = maxOf(places, given.count { it != UNSET && it > presentationTimeUs && it - presentationTimeUs < 1_000_000 })
        }
        given[next] = presentationTimeUs
        next = (next + 1) % MAX_PLACES
        if (back < limit) return false
        reported = true
        return true
    }

    companion object {
        private const val UNSET = Long.MIN_VALUE
        /** No more than a decoder can spare of its buffers. That many too late is too many to put in order. */
        const val MAX_PLACES = 6
    }
}

object StreamType {
    /** Picks the media type from the URL path; null lets ExoPlayer detect progressive formats (e.g. MPEG-TS). */
    fun mimeFromUrl(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    /**
     * True for a live channel's link whose length the player should not believe (report #234): many servers give a live
     * stream a made-up length. Local files and links ending in a film container keep theirs, as seeking in them needs it.
     */
    fun lengthIsMadeUp(url: String): Boolean {
        if (url.substringBefore(':').lowercase() in LOCAL_SCHEMES) return false
        val name = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        return name.substringAfterLast('.', "").lowercase() !in FILE_CONTAINERS
    }

    private val LOCAL_SCHEMES = setOf("file", "content", "asset", "android.resource")
    private val FILE_CONTAINERS = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "3gp")

    /** True when the first bytes of a response are an HLS playlist (used when a URL has no extension). */
    fun looksLikeHls(firstBytes: ByteArray): Boolean =
        firstBytes.toString(Charsets.UTF_8).trimStart('﻿', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")
}

/**
 * Decides when to reconnect and when to give up, for stream errors and stalls alike. A stream that
 * stays open but never delivers data raises no error, so stalls spend the same retry budget —
 * otherwise the spinner would turn forever instead of showing the error card.
 */
class Reconnector(
    private val watchdog: StallWatchdog,
    private val schedule: (delayMs: Long, issue: PlaybackIssue) -> Unit,
    private val giveUp: (PlaybackIssue, detail: String?) -> Unit,
) {
    /** Reconnects spent on the current channel since it last played. */
    var attempt = 0
        private set
    private var waiting = false

    /** A stand-in link from another playlist: give up at its first failure until it has played once. */
    var quick = false

    /** A (re)connection was opened. */
    fun onStarted() {
        waiting = false
        watchdog.reset()
    }

    fun onPlaying() {
        attempt = 0
        quick = false
    }

    /** New channel or "Try again": full budget. */
    fun reset() {
        attempt = 0
        waiting = false
        quick = false
        watchdog.reset()
    }

    /** True when the stream was found stuck (it reconnects, or gives up when the retries are spent). */
    fun onSample(nowMs: Long, isPlaying: Boolean, isBuffering: Boolean, positionMs: Long, arriving: Boolean = false): Boolean {
        if (waiting || !watchdog.onSample(nowMs, isPlaying, isBuffering, positionMs, arriving)) return false
        onIssue(PlaybackIssue.NO_CONNECTION, STALL_DETAIL)
        return true
    }

    /**
     * [played]: the link played a moment ago. "Not found" then is a hiccup at the provider, not a dead channel: it gets the
     * full schedule (TOX3 report #70, playback "freezing" while the server answered 404 for a few seconds).
     */
    fun onIssue(issue: PlaybackIssue, detail: String?, played: Boolean = false) {
        val retry = if (played && issue == PlaybackIssue.CHANNEL_UNAVAILABLE) RetryPolicy() else issue.retry
        val delay = if (quick) null else retry.nextDelay(attempt)
        if (delay == null) {
            waiting = false
            giveUp(issue, detail)
            return
        }
        attempt++
        waiting = true
        schedule(delay, issue)
    }

    companion object {
        const val STALL_DETAIL = "No data from the stream"
    }
}

/**
 * Some providers serve a channel in only one format. When a channel fails with a format or "not found"
 * kind of error, the same link in the other format (.ts <-> .m3u8) is tried once before the error shows.
 */
object StreamFallback {
    fun otherFormat(url: String): String? {
        val q = url.indexOf('?').let { if (it < 0) url.length else it }
        val path = url.substring(0, q)
        val rest = url.substring(q)
        return when {
            path.endsWith(".ts", ignoreCase = true) -> path.dropLast(3) + ".m3u8" + rest
            path.endsWith(".m3u8", ignoreCase = true) -> path.dropLast(5) + ".ts" + rest
            else -> null
        }
    }

    /** Busy accounts, denied access and a lost connection are not format problems: another format won't help. */
    fun worthTrying(issue: PlaybackIssue, alreadyTried: Boolean): Boolean = !alreadyTried && issue in setOf(
        PlaybackIssue.CHANNEL_UNAVAILABLE, PlaybackIssue.UNSUPPORTED_FORMAT, PlaybackIssue.UNKNOWN,
    )

    /**
     * An archive's next form (another link for the same programme) can be on another server: a "denied" or an
     * unreachable host from the first says nothing about it (GitHub #31). Only a busy account stays busy.
     */
    fun nextFormWorthTrying(issue: PlaybackIssue): Boolean = issue != PlaybackIssue.ACCOUNT_BUSY
}

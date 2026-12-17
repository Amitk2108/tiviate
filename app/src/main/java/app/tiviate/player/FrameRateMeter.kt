package app.tiviate.player

import kotlin.math.abs

/**
 * Works out a stream's frame rate from its frames' timestamps. MPEG-TS streams (most live IPTV) don't state it,
 * and "Match refresh rate" needs it: the shortest of the last [window] frame gaps that comes up at least
 * [REPEATS] times, snapped to a standard rate. A slow box drops frames, which only makes gaps longer (2, 3… frames).
 */
class FrameRateMeter(private val window: Int = 30) {
    private val gaps = LongArray(window)
    private var count = 0
    private var next = 0
    private var lastUs: Long? = null
    private var rate: Float? = null

    /** The frame shown at [presentationTimeUs]. Returns the rate once known: null until then, or for an unusual rate. */
    @Synchronized
    fun onFrame(presentationTimeUs: Long): Float? {
        val gap = lastUs?.let { presentationTimeUs - it }
        lastUs = presentationTimeUs
        // A jump in the stream (or a seek) isn't a frame gap.
        if (gap != null && gap in 1..MAX_GAP_US) {
            gaps[next] = gap
            next = (next + 1) % window
            if (count < window) count++
            if (count == window) rate = shortestRepeated()?.let { snap(1_000_000f / it) }
        }
        return rate
    }

    private fun shortestRepeated(): Long? {
        val sorted = gaps.sorted()
        return sorted.firstOrNull { g -> sorted.count { abs(it - g) <= g / 100 } >= REPEATS }
    }

    @Synchronized
    fun reset() {
        count = 0
        next = 0
        lastUs = null
        rate = null
    }

    internal companion object {
        const val MAX_GAP_US = 200_000L
        const val REPEATS = 3
        val STANDARD = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 48f, 50f, 59.94f, 60f)

        fun snap(fps: Float): Float? = STANDARD.minBy { abs(it - fps) }.takeIf { abs(it - fps) / it < 0.015f }
    }
}

/**
 * Tunnelled video hands frames straight to the TV chip and tells the app nothing per frame, only how many it showed: the
 * rate from that count over [spanMs] of playing (discussion #121, puxxi2003: "Match refresh rate" never switched with
 * tunneling on). Long enough that a frame or two counted late stays within [FrameRateMeter.snap]'s tolerance.
 */
// shortcut: frames the chip drops lower the count (4 % dropped reads 25 fps as 24); switch to the codec's own rate if a box shows it.
class FrameCountRate(private val spanMs: Long = 6_000) {
    private var startMs = -1L
    private var startCount = 0L

    fun reset() { startMs = -1L }

    /** A sample of the frames shown so far; the rate once [spanMs] of playing has passed (null until then, or if unusual). */
    fun onSample(nowMs: Long, playing: Boolean, shown: Long): Float? {
        if (!playing || startMs < 0 || shown < startCount) {
            startMs = if (playing) nowMs else -1L
            startCount = shown
            return null
        }
        val span = nowMs - startMs
        if (span < spanMs) return null
        val fps = (shown - startCount) * 1000f / span
        startMs = nowMs
        startCount = shown
        return FrameRateMeter.snap(fps)
    }
}

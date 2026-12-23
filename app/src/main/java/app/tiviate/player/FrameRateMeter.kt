package app.tiviate.player

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Works out a stream's frame rate from its frames' timestamps. MPEG-TS streams (most live IPTV) don't state it,
 * and "Match refresh rate" needs it: the average time per frame over the last [window] gaps, snapped to a standard rate.
 * A slow box drops frames, which only makes gaps longer (2, 3… frames): the shortest gap that comes up at least [REPEATS]
 * times tells how many frames each gap holds. Not the rate itself: timestamps can come in whole milliseconds, 16 and 17 ms
 * apart at 60 fps, and 16 ms alone reads as 62.5 fps, no standard rate (#95).
 */
class FrameRateMeter(private val window: Int = 30) {
    private val gaps = LongArray(window)
    private var count = 0
    private var next = 0
    private var lastUs: Long? = null
    private var rate: Float? = null
    private var other: Float? = null
    private var otherCount = 0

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
            if (count == window) settle(averageFrameUs()?.let { snap((1_000_000 / it).toFloat()) })
        }
        return rate
    }

    /** The first rate counts at once; another one, which may switch the TV's mode again, once a whole [window] of frames agrees. */
    private fun settle(found: Float?) {
        val now = rate
        when {
            now == null -> rate = found
            // 60 and 59.94 (24 and 23.976) are too close to tell apart in rounded timestamps: the first answer stays.
            found == null || same(found, now) -> otherCount = 0
            else -> {
                if (other?.let { same(found, it) } != true) otherCount = 0
                other = found
                if (++otherCount >= window) { rate = found; otherCount = 0 }
            }
        }
    }

    private fun same(a: Float, b: Float) = abs(a - b) / b < 0.002f

    /** The time per frame over all gaps, each counted as the whole number of frames it holds; null when most fit none. */
    private fun averageFrameUs(): Double? {
        val shortest = shortestRepeated() ?: return null
        val single = gaps.filter { it in shortest..shortest + shortest / 100 + ROUNDING_US }.average()
        val whole = gaps.filter { abs(it / single - (it / single).roundToInt()) < 0.35 }
        return if (whole.size >= window / 2) whole.sum().toDouble() / whole.sumOf { (it / single).roundToInt() } else null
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
        otherCount = 0
    }

    internal companion object {
        const val MAX_GAP_US = 200_000L
        const val REPEATS = 3
        /** A gap between two timestamps in whole milliseconds is up to this much off. */
        const val ROUNDING_US = 1_000L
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

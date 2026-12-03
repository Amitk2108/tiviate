package app.tiviate.player

import kotlin.math.abs

/**
 * Works out a stream's frame rate from its frames' timestamps. MPEG-TS streams (most live IPTV) don't state it,
 * and "Match refresh rate" needs it: the median of the last [window] frame gaps, snapped to a standard rate.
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
            if (count == window) rate = snap(1_000_000f / gaps.sorted()[window / 2])
        }
        return rate
    }

    @Synchronized
    fun reset() {
        count = 0
        next = 0
        lastUs = null
        rate = null
    }

    private companion object {
        const val MAX_GAP_US = 200_000L
        val STANDARD = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 48f, 50f, 59.94f, 60f)

        fun snap(fps: Float): Float? = STANDARD.minBy { abs(it - fps) }.takeIf { abs(it - fps) / it < 0.015f }
    }
}

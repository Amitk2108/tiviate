package app.tiviate.ui.player

import android.os.SystemClock

/**
 * When the last channel switch happened. A TextureView keeps the picture of the channel being left
 * while the next one loads, so the spinner is held back for a moment instead of covering it at once.
 */
object ChannelSwitch {
    private const val GRACE_MS = 1_500L

    @Volatile private var at = 0L

    fun mark() { at = SystemClock.elapsedRealtime() }

    /** True just after a switch: the previous channel's picture is still the one on screen. */
    fun holdingRecent(): Boolean = SystemClock.elapsedRealtime() - at < GRACE_MS
}

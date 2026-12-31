package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import app.tiviate.data.BufferPreset

/**
 * Media3's load control, told when what counts as loaded isn't there. An HLS part counts for the time its list gives it,
 * not for the pictures and sound in it. When a list jumps ahead (another server's clock, parts without content), Media3
 * stopped loading as "enough" was loaded, both decoders ran dry, and nothing was loaded until the stream started again
 * (reports 661, 680, 707: 18 to 31 s "loaded", nothing to play, a stop of 20 s). [untrueMs] is left out of what is loaded.
 */
@UnstableApi
internal class RealLoadControl(preset: BufferPreset, targetBytes: Int) : DefaultLoadControl(
    DefaultAllocator(/* trimOnReset = */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    // Each time twice: for streams and for local files.
    preset.minMs, preset.minMs, preset.maxMs, preset.maxMs, preset.startMs, preset.startMs, preset.restartMs, preset.restartMs,
    // The byte limit wins over time: a film downloads faster than it plays, and the time-first buffer (~144 MB) filled a
    // Fire TV's 384 MB heap while a film played (reports 280, 291). Playback starts once the limit is reached, so nothing
    // waits for time that no longer fits.
    targetBytes, /* prioritizeTimeOverSizeThresholds = */ false, /* ... for local files = */ false,
    /* backBufferDurationMs = */ 0, /* retainBackBufferFromKeyframe = */ false,
) {
    @Volatile var untrueMs = 0L

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val untrue = untrueMs
        if (untrue == 0L) return super.shouldContinueLoading(parameters)
        return super.shouldContinueLoading(
            with(parameters) {
                LoadControl.Parameters(
                    playerId, timeline, mediaPeriodId, playbackPositionUs, (bufferedDurationUs - untrue * 1_000).coerceAtLeast(0),
                    playbackSpeed, playWhenReady, rebuffering, targetLiveOffsetUs, lastRebufferRealtimeMs,
                )
            },
        )
    }
}

/** The player waits although enough counts as loaded, and no decoder has been given anything for [samples] samples in a row. */
internal class EmptyBufferWatch(private val samples: Int = 3) {
    private var given = -1
    private var same = 0

    /** [waiting]: loading with enough loaded. [givenNow]: what both decoders were given so far. True once for each such stop. */
    fun onSample(waiting: Boolean, givenNow: Int): Boolean {
        if (!waiting || givenNow != given) {
            given = givenNow
            same = 0
            return false
        }
        return ++same == samples
    }
}

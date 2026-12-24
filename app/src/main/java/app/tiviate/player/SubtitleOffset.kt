package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Shifts a subtitle sample's presentation time by [offsetUs] (+ = later, - = earlier).
 * Sentinel timestamps ([C.TIME_UNSET], [C.TIME_END_OF_SOURCE]) and zero offsets pass through
 * untouched; arithmetic overflows saturate and negative results clamp to 0.
 */
internal fun shiftSubtitleTime(timeUs: Long, offsetUs: Long): Long {
    if (timeUs == C.TIME_UNSET || timeUs == C.TIME_END_OF_SOURCE || offsetUs == 0L) return timeUs
    val shifted = try {
        Math.addExact(timeUs, offsetUs)
    } catch (_: ArithmeticException) {
        if (offsetUs > 0L) Long.MAX_VALUE else 0L
    }
    return shifted.coerceAtLeast(0L)
}

/**
 * Inverse of [shiftSubtitleTime]: converts a playback timeline position back to the underlying
 * subtitle stream's unshifted time (used for [SampleStream.skipData] and buffer discard guards).
 */
internal fun unshiftSubtitleTime(positionUs: Long, offsetUs: Long): Long {
    if (positionUs == C.TIME_UNSET || positionUs == C.TIME_END_OF_SOURCE || offsetUs == 0L) return positionUs
    val unshifted = try {
        Math.subtractExact(positionUs, offsetUs)
    } catch (_: ArithmeticException) {
        if (offsetUs > 0L) 0L else Long.MAX_VALUE
    }
    return unshifted.coerceAtLeast(0L)
}

/**
 * Computes the safe discard position for [MediaPeriod.discardBuffer]. When subtitles are delayed
 * ([offsetUs] > 0), pulling the discard position back by [offsetUs] prevents Media3 from dropping
 * still-unread subtitle samples out of the underlying [androidx.media3.exoplayer.source.SampleQueue].
 */
internal fun subtitleDiscardPosition(positionUs: Long, offsetUs: Long): Long {
    if (offsetUs <= 0L || positionUs == C.TIME_UNSET || positionUs == C.TIME_END_OF_SOURCE) return positionUs
    return minOf(positionUs, unshiftSubtitleTime(positionUs, offsetUs))
}

/**
 * Wraps any [MediaSource] (progressive, HLS, DASH, or [androidx.media3.exoplayer.source.MergingMediaSource]
 * with external subtitles) so text track samples are shifted live by [offsetUs] without rebuilding
 * the player or reconnecting the stream.
 */
@UnstableApi
internal class SubtitleOffsetMediaSource(
    mediaSource: MediaSource,
    private val offsetUs: () -> Long,
) : WrappingMediaSource(mediaSource) {

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long,
    ): MediaPeriod = SubtitleOffsetMediaPeriod(mediaSource.createPeriod(id, allocator, startPositionUs), offsetUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        mediaSource.releasePeriod((mediaPeriod as SubtitleOffsetMediaPeriod).delegate)
    }
}

/**
 * Wraps a [MediaPeriod] to intercept text [SampleStream]s with [DelayedSampleStream] and guard
 * [discardBuffer] against prematurely discarding delayed subtitle samples.
 */
@UnstableApi
internal class SubtitleOffsetMediaPeriod(
    val delegate: MediaPeriod,
    private val offsetUs: () -> Long,
) : MediaPeriod, MediaPeriod.Callback {

    private var callback: MediaPeriod.Callback? = null

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        delegate.prepare(this, positionUs)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) {
        callback?.onPrepared(this)
    }

    override fun onContinueLoadingRequested(source: MediaPeriod) {
        callback?.onContinueLoadingRequested(this)
    }

    override fun maybeThrowPrepareError() = delegate.maybeThrowPrepareError()

    override fun getTrackGroups(): TrackGroupArray = delegate.getTrackGroups()

    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> =
        delegate.getStreamKeys(trackSelections)

    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        val childStreams = Array<SampleStream?>(streams.size) { i ->
            val stream = streams[i]
            if (stream is DelayedSampleStream) stream.delegate else stream
        }
        val startPositionUs = delegate.selectTracks(
            selections,
            mayRetainStreamFlags,
            childStreams,
            streamResetFlags,
            positionUs,
        )
        for (i in streams.indices) {
            val child = childStreams[i]
            val isText = selections.getOrNull(i)?.trackGroup?.type == C.TRACK_TYPE_TEXT
            streams[i] = if (isText && child != null) {
                val existing = streams[i] as? DelayedSampleStream
                if (existing != null && existing.delegate === child) existing else DelayedSampleStream(child, offsetUs)
            } else {
                child
            }
        }
        return startPositionUs
    }

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        delegate.discardBuffer(subtitleDiscardPosition(positionUs, offsetUs()), toKeyframe)
    }

    override fun readDiscontinuity(): Long = delegate.readDiscontinuity()

    override fun seekToUs(positionUs: Long): Long = delegate.seekToUs(positionUs)

    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
        delegate.getAdjustedSeekPositionUs(positionUs, seekParameters)

    override fun getBufferedPositionUs(): Long = delegate.getBufferedPositionUs()

    override fun getNextLoadPositionUs(): Long = delegate.getNextLoadPositionUs()

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = delegate.continueLoading(loadingInfo)

    override fun isLoading(): Boolean = delegate.isLoading()

    override fun reevaluateBuffer(positionUs: Long) = delegate.reevaluateBuffer(positionUs)

    override fun setEndPositionUs(endPositionUs: Long): Long = delegate.setEndPositionUs(endPositionUs)
}

/**
 * [SampleStream] decorator for text tracks that applies the live [offsetUs] shift on each read
 * buffer and shifts [skipData] positions inversely so seeks and fast-forwards stay aligned.
 */
@UnstableApi
internal class DelayedSampleStream(
    val delegate: SampleStream,
    private val offsetUs: () -> Long,
) : SampleStream {

    override fun isReady(): Boolean = delegate.isReady()

    override fun maybeThrowError() = delegate.maybeThrowError()

    override fun getFlags(): Int = delegate.getFlags()

    override fun readData(
        formatHolder: FormatHolder,
        buffer: DecoderInputBuffer,
        readFlags: Int,
    ): Int {
        val result = delegate.readData(formatHolder, buffer, readFlags)
        if (result == C.RESULT_BUFFER_READ && !buffer.isEndOfStream && buffer.timeUs != C.TIME_UNSET) {
            buffer.timeUs = shiftSubtitleTime(buffer.timeUs, offsetUs())
        }
        return result
    }

    override fun skipData(positionUs: Long): Int =
        delegate.skipData(unshiftSubtitleTime(positionUs, offsetUs()))
}

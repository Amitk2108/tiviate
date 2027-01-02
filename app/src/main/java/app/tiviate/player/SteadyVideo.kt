package app.tiviate.player

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ThrowingRunnable
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer

/**
 * Media3's video renderer, with two differences:
 *
 * - [onPicture] is told of every picture the decoder gives out, also those left out as late. Reports 506 and 513 (Amlogic):
 *   one picture in four came two or more places too late. Media3 leaves such a picture out and tells nobody, so
 *   [OutOfOrderWatch] saw only the ones in order, and the channel looked like one the box is too slow for.
 * - A box that is always a little late shows a late picture every 40 ms, not every 100 (report 548: 10 pictures a second
 *   of the 54 its decoder gave).
 * - With [newDecoder] each channel gets a decoder of its own. Media3 hands the last channel's on, which on some boxes then
 *   takes pictures in and gives none out (reports 500, 532, 553, 564, 580, 584, 615, 621).
 * - [keepOverSize] is asked before the last channel's decoder is kept for a channel with a picture of another size.
 * - Every picture gets a refresh of the screen of its own ([OwnRefresh]); [refreshNs] is how long one takes.
 * - The decoder is told an even size. Many refuse to start with an odd one, as a 720×405 file says of itself (reports 585,
 *   808); the real size comes from the pictures.
 */
@UnstableApi
internal class SteadyVideoRenderer(
    builder: Builder,
    private val newDecoder: () -> Boolean,
    private val keepOverSize: (decoder: String) -> Boolean,
    private val refreshNs: () -> Long,
    private val onPicture: (timeUs: Long) -> Unit,
) : MediaCodecVideoRenderer(builder) {
    private val ownRefresh = OwnRefresh()
    /** Until the channel's first format: another size after that is another quality of the same stream. */
    private var channelStarts = false

    override fun getMediaFormat(
        format: Format, codecMimeType: String, codecMaxValues: CodecMaxValues, codecOperatingRate: Float,
        deviceNeedsNoPostProcessWorkaround: Boolean, tunnelingAudioSessionId: Int,
    ): MediaFormat = super.getMediaFormat(
        format, codecMimeType, codecMaxValues, codecOperatingRate, deviceNeedsNoPostProcessWorkaround, tunnelingAudioSessionId,
    ).apply {
        if (format.width > 0 && format.height > 0) {
            setInteger(MediaFormat.KEY_WIDTH, format.width + format.width % 2)
            setInteger(MediaFormat.KEY_HEIGHT, format.height + format.height % 2)
        }
    }

    /** Media3 would leave out a picture that falls on the refresh of the one before. */
    override fun shouldSkipBuffersWithIdenticalReleaseTime(): Boolean = false

    override fun renderOutputBufferV21(codec: MediaCodecAdapter, index: Int, presentationTimeUs: Long, releaseTimeNs: Long) {
        val at = ownRefresh.place(releaseTimeNs, refreshNs())
        if (at == null) skipOutputBuffer(codec, index, presentationTimeUs) else super.renderOutputBufferV21(codec, index, presentationTimeUs, at)
    }

    // After a seek, a pause or on another surface the first picture is shown at once: what was before doesn't count.
    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        ownRefresh.reset()
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    override fun onStarted() {
        ownRefresh.reset()
        super.onStarted()
    }

    override fun handleMessage(messageType: Int, message: Any?) {
        if (messageType == Renderer.MSG_SET_VIDEO_OUTPUT) ownRefresh.reset()
        super.handleMessage(messageType, message)
    }

    override fun onDisabled() {
        super.onDisabled()
        if (newDecoder()) releaseCodec()
    }

    override fun onEnabled(joining: Boolean, mayRenderStartOfStream: Boolean) {
        SentPictures.newStream()
        channelStarts = true
        super.onEnabled(joining, mayRenderStartOfStream)
    }

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? =
        super.onInputFormatChanged(formatHolder).also { channelStarts = false }

    override fun canReuseCodec(codecInfo: MediaCodecInfo, oldFormat: Format, newFormat: Format, streamInfo: Boolean): DecoderReuseEvaluation {
        val reuse = super.canReuseCodec(codecInfo, oldFormat, newFormat, streamInfo)
        val sameSize = oldFormat.width == newFormat.width && oldFormat.height == newFormat.height
        if (!channelStarts || sameSize || reuse.result == DecoderReuseEvaluation.REUSE_RESULT_NO || keepOverSize(codecInfo.name)) return reuse
        return DecoderReuseEvaluation(
            codecInfo.name, oldFormat, newFormat, DecoderReuseEvaluation.REUSE_RESULT_NO, DecoderReuseEvaluation.DISCARD_REASON_VIDEO_RESOLUTION_CHANGED,
        )
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        SentPictures.onPicture(buffer.timeUs)
        super.onQueueInputBuffer(buffer)
    }

    override fun onProcessedOutputBuffer(presentationTimeUs: Long) {
        super.onProcessedOutputBuffer(presentationTimeUs)
        onPicture(presentationTimeUs)
    }

    override fun shouldForceRenderOutputBuffer(earlyUs: Long, elapsedSinceLastRenderUs: Long): Boolean =
        super.shouldForceRenderOutputBuffer(earlyUs, elapsedSinceLastRenderUs) || showThoughLate(earlyUs, elapsedSinceLastRenderUs)
}

/**
 * A picture a little too late is still shown when the last one was [SHOW_EVERY_US] ago. Only up to where Media3 jumps to the
 * next key frame to catch up: it asks this first, so in 1.6.3 a decoder slower than 25 pictures a second never caught up, and
 * the picture went on in slow motion with the sound right (GitHub #224).
 */
internal fun showThoughLate(earlyUs: Long, sinceLastUs: Long): Boolean = earlyUs in CATCH_UP_US until LATE_US && sinceLastUs > SHOW_EVERY_US

/** From here on Media3 leaves a picture out. */
private const val LATE_US = -30_000L
/** From here on it goes on at the next key frame. */
private const val CATCH_UP_US = -500_000L
private const val SHOW_EVERY_US = 40_000L

/**
 * Decoders that don't survive a picture of another size, without always saying so. Amlogic: they fail, or bring the box down
 * (androidx/media#3570, Android 14), or go on in bursts with stops for as long as they live (#3457, Android 11), which no
 * count of pictures shows. Nvidia: green and old pictures. Android's software ones: one took 1123 pictures and gave one (report
 * 717). A new one costs about 0.1 s. MediaTek's stay: there it is the new
 * decoder on the same surface that fails.
 */
internal fun needsNewDecoderForSize(decoder: String): Boolean = decoder.contains("amlogic", ignoreCase = true) ||
    listOf("OMX.Nvidia", "c2.android.", "OMX.google.").any { decoder.startsWith(it, ignoreCase = true) }

/** An H.264 picture its stream calls interlaced: its two fields may come as two inputs. */
@UnstableApi
internal fun interlacedH264(format: Format): Boolean {
    val sps = format.initializationData.firstOrNull()?.takeIf { format.sampleMimeType == MimeTypes.VIDEO_H264 } ?: return false
    // Behind the start code, of three or four bytes.
    val unit = sps.indexOf(1) + 1
    return runCatching { !NalUnitUtil.parseSpsNalUnit(sps, unit, sps.size).frameMbsOnlyFlag }.getOrDefault(false)
}

/**
 * Two pictures on one refresh of the screen: only one is ever seen. Media3 puts each on the refresh nearest its time and
 * leaves out the second, which is right when there are more pictures than refreshes. But an interlaced channel comes as two
 * pictures with (nearly) the same time, on Amlogic boxes above all, and there it left out what the screen had room for:
 * every second picture (report 634: 1,121 of 2,244), or one in a hundred, a small jerk every few seconds (622, 625; also
 * 538, 580, 615 and SileC in discussion #208). None of them counted as late.
 *
 * Such a picture goes on the next refresh, when that one is free. Never later, so the picture stays with the sound.
 */
internal class OwnRefresh {
    /** The refresh the last picture went to. */
    private var takenNs: Long? = null
    private var leftOut = false

    fun reset() {
        takenNs = null
        leftOut = false
    }

    /** When to show the picture meant for [wantedNs], or null when the screen has no refresh for it. [refreshNs] 0: not known. */
    fun place(wantedNs: Long, refreshNs: Long): Long? {
        // How long after its own time the first free refresh comes. Compared in halves: the times are the screen's only roughly.
        val waitNs = takenNs?.let { it + refreshNs - wantedNs } ?: 0
        val at = when {
            refreshNs <= 0 -> wantedNs.takeIf { it != takenNs }
            waitNs <= refreshNs / 2 -> wantedNs
            waitNs <= refreshNs * 3 / 2 -> wantedNs + refreshNs
            // Never two in a row: a time far back is another place in the stream.
            else -> wantedNs.takeIf { leftOut }
        }
        leftOut = at == null
        if (at != null) takenNs = at
        return at
    }
}

/**
 * A decoder whose pictures are handed on in the order of their times. With [depth] 0 everything passes straight through;
 * otherwise that many pictures are kept back, and the earliest of them goes first.
 */
@UnstableApi
internal class OrderedCodec(
    private val codec: MediaCodecAdapter,
    private val depth: () -> Int,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : MediaCodecAdapter by codec {
    private class Given(val index: Int, val offset: Int, val size: Int, val timeUs: Long, val flags: Int) {
        constructor(index: Int, info: MediaCodec.BufferInfo) : this(index, info.offset, info.size, info.presentationTimeUs, info.flags)
    }

    private val kept = ArrayList<Given>()
    /** The stream's end or a new format, which came while pictures were kept: they go first. */
    private var after: Given? = null
    private var lastGivenAt = 0L
    /** No more than this decoder can spare: one that has to wait for every picture gets fewer kept back. */
    private var most = Int.MAX_VALUE
    private var newSinceWait = 0
    private var waits = 0

    override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
        val keep = minOf(depth(), most)
        while (after == null && kept.size <= keep) {
            val index = codec.dequeueOutputBufferIndex(bufferInfo)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                // A decoder waiting for its buffers back gives no more until it gets one.
                if (kept.isEmpty() || clock() - lastGivenAt < WAIT_MS) return index
                // No more than a handful of pictures from one wait to the next, time after time: it's the buffers. Not always one
                // for each one handed on: one that takes a moment to use a buffer again gives all it has at once, and with 200 ms
                // for every three or four pictures most came too late (reports 749 to 869). A stream that stalls gives none.
                if (newSinceWait > 0) {
                    waits = if (newSinceWait <= FEW) waits + 1 else 0
                    newSinceWait = 0
                    if (waits >= MAX_WAITS) { most = minOf(kept.size, most) - 1; waits = 0 }
                }
                break
            }
            val picture = index >= 0 && bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0
            if (kept.isEmpty() && (keep == 0 || !picture)) return index
            if (picture) { kept += Given(index, bufferInfo); newSinceWait++ } else after = Given(index, bufferInfo)
            lastGivenAt = clock()
        }
        val next = kept.minByOrNull { it.timeUs }?.also { kept.remove(it) } ?: after!!.also { after = null }
        bufferInfo.set(next.offset, next.size, next.timeUs, next.flags)
        return next.index
    }

    override fun flush() {
        forget()
        codec.flush()
    }

    override fun release() {
        forget()
        codec.release()
    }

    private fun forget() {
        kept.clear()
        after = null
    }

    // Kotlin's "by" leaves out a Java interface's default methods.
    override fun <E : Exception> useBuffer(runnable: ThrowingRunnable<E>) = codec.useBuffer(runnable)
    override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener): Boolean = codec.registerOnBufferAvailableListener(listener)

    private companion object {
        const val WAIT_MS = 200L
        const val MAX_WAITS = 3
        const val FEW = 8
    }
}

/**
 * The channel's bitrate, for the info bar (Reddit, Beneficial_Pool7643: which of twenty copies of a game is the best one):
 * all that came in, over the part of the stream it holds. Not over the time it took: HLS comes in bursts.
 */
class BitrateMeter {
    private var bytes = 0L
    private var fromMs = -1L

    fun reset() { fromMs = -1L }

    /** [came]: bytes since the last call. [loadedMs]: how much of the stream has come by now, played or waiting. Kbit/s, in steps of 100. */
    fun onSample(came: Long, loadedMs: Long): Int? {
        if (fromMs < 0) { fromMs = loadedMs; bytes = 0; return null }
        bytes += came
        val span = loadedMs - fromMs
        if (span < SPAN_MS) return null
        return (bytes * 8 / span / 100 * 100).toInt().takeIf { it > 0 }
    }

    private companion object { const val SPAN_MS = 8_000L }
}

/**
 * Report 507 (Google RT-X3): "on some channels the remote hangs, then no other channel can be chosen". A box's decoder that
 * never returns holds Media3's playback thread, and every next channel was handed to that same thread. It is asked
 * once a tick; without an answer for [limitMs] the player is a new one.
 */
class AnswerWatch(private val limitMs: Long = 6_000) {
    private var askedAtMs = 0L
    @Volatile private var answered = true

    /** Also for anything else heard from the thread: at its first start one was 6 s slow, not hung (report 703). */
    fun reset() { answered = true }

    /** How long the thread owes an answer. */
    fun silentMs(nowMs: Long): Long = if (answered) 0 else nowMs - askedAtMs

    /** [ask] has the thread call back. True when it didn't in time (then it starts afresh). */
    fun onSample(nowMs: Long, ask: (answer: () -> Unit) -> Unit): Boolean {
        if (answered) {
            answered = false
            askedAtMs = nowMs
            ask { answered = true }
            return false
        }
        if (nowMs - askedAtMs < limitMs) return false
        reset()
        return true
    }
}

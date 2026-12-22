package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.tanh

/**
 * Volume boost and night mode (Reddit, iAm_Dhillon) for decoded PCM16 sound, any number of channels. Boost raises
 * everything by [boostDb]; night mode compresses (loud parts quieter, quiet speech louder). A soft limiter keeps the
 * result from clipping. Sound passed straight to the TV (Dolby, DTS) never reaches an audio processor.
 */
@UnstableApi
internal class Loudness(private val boostDb: Int, private val night: Boolean) : BaseAudioProcessor() {
    private val gain = 10f.pow(boostDb / 20f) * (if (night) NIGHT_MAKEUP else 1f)
    private var envelope = 0f
    private var attack = 0f
    private var release = 0f
    private var channels = 2
    private val partial = ByteBuffer.allocate(2).order(ByteOrder.nativeOrder())

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || (boostDb <= 0 && !night)) return AudioFormat.NOT_SET
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: androidx.media3.common.audio.AudioProcessor.StreamMetadata) {
        partial.clear()
        envelope = 0f
        if (outputAudioFormat == AudioFormat.NOT_SET) return
        channels = outputAudioFormat.channelCount.coerceAtLeast(1)
        val rate = outputAudioFormat.sampleRate.toFloat()
        attack = 1 - exp(-1f / (rate * ATTACK_S))
        release = 1 - exp(-1f / (rate * RELEASE_S))
    }

    override fun onReset() {
        partial.clear()
        envelope = 0f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frameBytes = 2 * channels
        val count = inputBuffer.remaining() / frameBytes
        val output = replaceOutputBuffer(count * frameBytes)
        val frame = FloatArray(channels)
        repeat(count) {
            var peak = 0f
            for (c in 0 until channels) {
                val v = inputBuffer.short / 32768f
                frame[c] = v
                peak = maxOf(peak, abs(v))
            }
            val factor = if (night) gain * compression(peak) else gain
            for (c in 0 until channels) output.putShort((limit(frame[c] * factor) * 32767f).toInt().toShort())
        }
        // A frame split across buffers doesn't happen with whole-frame buffers from Media3; anything left is dropped.
        inputBuffer.position(inputBuffer.limit())
        output.flip()
    }

    /** Night mode: above the threshold the level rises at a quarter of the input's rate (4:1), on a smoothed envelope. */
    private fun compression(peak: Float): Float {
        envelope += (if (peak > envelope) attack else release) * (peak - envelope)
        if (envelope <= THRESHOLD) return 1f
        return (THRESHOLD + (envelope - THRESHOLD) / RATIO) / envelope
    }

    companion object {
        private const val THRESHOLD = 0.18f // about −15 dBFS
        private const val RATIO = 4f
        private const val NIGHT_MAKEUP = 1.6f // about +4 dB, so quiet speech ends up louder
        private const val ATTACK_S = 0.005f
        private const val RELEASE_S = 0.25f
        private const val KNEE = 0.9f

        /** Soft limiter: unchanged up to [KNEE], then eased towards full scale instead of clipping. */
        internal fun limit(x: Float): Float {
            val a = abs(x)
            if (a <= KNEE) return x
            val eased = KNEE + (1 - KNEE) * tanh((a - KNEE) / (1 - KNEE))
            return if (x < 0) -eased else eased
        }
    }
}

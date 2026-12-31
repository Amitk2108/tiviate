package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Fills short holes in the sound with silence. Where a channel loses part of its sound (reports 644, 663, 678: every second
 * block of a quarter of a second), Media3 moves its clock over each hole. The picture follows that clock, so its pictures come
 * late, and the channel plays faster than it arrives until nothing is left to play. With silence in the hole the clock runs on.
 * Decoded sound only. A longer hole mostly misses its picture too: there Media3 goes on at once, as before.
 */
@UnstableApi
internal open class SteadySoundSink(sink: AudioSink, private val onHole: (Long) -> Unit = {}) : ForwardingAudioSink(sink) {
    private var rate = 0
    /** The bytes of one sample of every channel; 0 while the sound is sent undecoded. */
    private var frameBytes = 0
    /** The sound handed over so far: [frames] from [startUs] on, as Media3's own clock counts it. */
    private var startUs = C.TIME_UNSET
    private var frames = 0L
    /** Where the last block ends by its own time. */
    private var lastEndUs = 0L
    /** The block being taken: the player hands it over again until it is taken whole. */
    private var current: ByteBuffer? = null
    private var silence: ByteBuffer? = null
    private var silenceAtUs = 0L

    override fun configure(config: AudioSink.AudioSinkConfig) {
        super.configure(config)
        val f = config.format
        val decoded = f.sampleMimeType == MimeTypes.AUDIO_RAW && f.pcmEncoding != Format.NO_VALUE && f.channelCount > 0 && f.sampleRate > 0
        rate = f.sampleRate
        frameBytes = if (decoded) Util.getPcmFrameSize(f.pcmEncoding, f.channelCount) else 0
        startAgain()
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (frameBytes == 0) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (buffer !== current) {
            if (silence == null && startUs != C.TIME_UNSET) {
                val endUs = startUs + Util.sampleCountToDurationUs(frames, rate)
                val holeUs = presentationTimeUs - endUs
                // A hole, not a stream whose times slowly run away from its sound: the step from the last block shows it.
                if (holeUs in HOLE_US && presentationTimeUs - lastEndUs >= HOLE_US.first) {
                    silence = ByteBuffer.allocateDirect(Util.durationUsToSampleCount(holeUs, rate).toInt() * frameBytes).order(ByteOrder.nativeOrder())
                    silenceAtUs = endUs
                    onHole(holeUs)
                } else if (abs(holeUs) > MEDIA3_JUMP_US) startUs = C.TIME_UNSET // Media3 moves its clock here
            }
            val fill = silence
            if (fill != null) {
                val filled = fill.limit() / frameBytes
                if (!super.handleBuffer(fill, silenceAtUs, 1)) return false
                frames += filled
                silence = null
            }
            if (startUs == C.TIME_UNSET) { startUs = presentationTimeUs; frames = 0 }
            val count = buffer.remaining() / frameBytes
            frames += count
            lastEndUs = presentationTimeUs + Util.sampleCountToDurationUs(count.toLong(), rate)
            current = buffer
        }
        val taken = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (taken) current = null
        return taken
    }

    override fun handleDiscontinuity() { super.handleDiscontinuity(); startAgain() }

    override fun flush() { super.flush(); startAgain() }

    override fun reset() { super.reset(); startAgain() }

    private fun startAgain() {
        startUs = C.TIME_UNSET
        current = null
        silence = null
    }

    private companion object {
        val HOLE_US = 100_000L..1_000_000L
        /** From here on Media3's sink takes a block's own time over its count. */
        const val MEDIA3_JUMP_US = 200_000L
    }
}

/**
 * Reports 649, 663, 678: channels whose Dolby Digital sound comes damaged. Media3 takes any two bytes that look like the
 * start of a frame for one. What it then read ended the channel (its reader failed, or the sound had "no type"), or switched
 * the sound to Dolby Digital+ and back. Here such a frame is left out, and another kind of sound counts from its second frame.
 */
@UnstableApi
internal class DolbyGuardReaders(private val inner: TsPayloadReader.Factory) : TsPayloadReader.Factory {
    override fun createInitialPayloadReaders() = inner.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? {
        val reader = inner.createPayloadReader(streamType, esInfo) ?: return null
        return if (streamType == TsExtractor.TS_STREAM_TYPE_AC3 || streamType == TsExtractor.TS_STREAM_TYPE_E_AC3) DolbyGuard(reader) else reader
    }
}

@UnstableApi
internal class DolbyGuard(private val reader: TsPayloadReader) : TsPayloadReader {
    override fun init(timestampAdjuster: TimestampAdjuster, output: ExtractorOutput, idGenerator: TsPayloadReader.TrackIdGenerator) {
        reader.init(
            timestampAdjuster,
            object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = output.track(id, type).let { if (type == C.TRACK_TYPE_AUDIO) SettledSound(it) else it }

                override fun endTracks() = output.endTracks()

                override fun seekMap(seekMap: SeekMap) = output.seekMap(seekMap)
            },
            idGenerator,
        )
    }

    override fun seek() = reader.seek()

    override fun consume(data: ParsableByteArray, flags: Int) {
        try {
            reader.consume(data, flags)
        } catch (e: IndexOutOfBoundsException) {
            reader.seek() // a frame header that can't be: on from the next packet of sound
        }
    }
}

/** A sound track whose kind changes only once two frames in a row have the new one, and never to none. */
@UnstableApi
internal class SettledSound(private val track: TrackOutput) : TrackOutput by track {
    private var settled: Format? = null
    private var next: Format? = null
    private var nextFrames = 0

    override fun format(format: Format) {
        val now = settled
        next = format.takeUnless { now != null && it.sampleMimeType == now.sampleMimeType && it.channelCount == now.channelCount && it.sampleRate == now.sampleRate }
        nextFrames = 0
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        next?.let { f ->
            // Its bytes stay unclaimed in the track, which skips them.
            if (f.sampleMimeType == null || (settled != null && ++nextFrames < 2)) return
            track.format(f)
            settled = f
            next = null
        }
        track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }
}

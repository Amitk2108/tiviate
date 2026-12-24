package app.tiviate.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.sync.HttpClients
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.LooperMode

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class SubtitleOffsetTest {

    @Test
    fun shiftSubtitleTimeHandlesPositiveNegativeZeroClampOverflowAndSentinels() {
        assertEquals(1_500_000L, shiftSubtitleTime(1_000_000L, 500_000L))
        assertEquals(500_000L, shiftSubtitleTime(1_000_000L, -500_000L))
        assertEquals(1_000_000L, shiftSubtitleTime(1_000_000L, 0L))
        assertEquals(-250_000L, shiftSubtitleTime(-250_000L, 0L))
        assertEquals(0L, shiftSubtitleTime(100_000L, -500_000L))
        assertEquals(Long.MAX_VALUE, shiftSubtitleTime(Long.MAX_VALUE - 10L, 100L))
        assertEquals(0L, shiftSubtitleTime(Long.MIN_VALUE + 10L, -100L))
        assertEquals(C.TIME_UNSET, shiftSubtitleTime(C.TIME_UNSET, 500_000L))
        assertEquals(C.TIME_END_OF_SOURCE, shiftSubtitleTime(C.TIME_END_OF_SOURCE, 500_000L))
        assertEquals(C.TIME_UNSET, shiftSubtitleTime(C.TIME_UNSET, -500_000L))
        assertEquals(C.TIME_END_OF_SOURCE, shiftSubtitleTime(C.TIME_END_OF_SOURCE, -500_000L))
    }

    @Test
    fun unshiftSubtitleTimeHandlesPositiveNegativeZeroClampOverflowAndSentinels() {
        assertEquals(500_000L, unshiftSubtitleTime(1_000_000L, 500_000L))
        assertEquals(1_500_000L, unshiftSubtitleTime(1_000_000L, -500_000L))
        assertEquals(1_000_000L, unshiftSubtitleTime(1_000_000L, 0L))
        assertEquals(-250_000L, unshiftSubtitleTime(-250_000L, 0L))
        assertEquals(0L, unshiftSubtitleTime(100_000L, 500_000L))
        assertEquals(Long.MAX_VALUE, unshiftSubtitleTime(Long.MAX_VALUE - 10L, -100L))
        assertEquals(0L, unshiftSubtitleTime(Long.MIN_VALUE + 10L, 100L))
        assertEquals(C.TIME_UNSET, unshiftSubtitleTime(C.TIME_UNSET, 500_000L))
        assertEquals(C.TIME_END_OF_SOURCE, unshiftSubtitleTime(C.TIME_END_OF_SOURCE, 500_000L))
    }

    @Test
    fun subtitleDiscardPositionGuardsOnlyPositiveDelays() {
        assertEquals(8_000_000L, subtitleDiscardPosition(10_000_000L, 2_000_000L))
        assertEquals(0L, subtitleDiscardPosition(1_000_000L, 2_000_000L))
        assertEquals(10_000_000L, subtitleDiscardPosition(10_000_000L, -2_000_000L))
        assertEquals(10_000_000L, subtitleDiscardPosition(10_000_000L, 0L))
        assertEquals(C.TIME_UNSET, subtitleDiscardPosition(C.TIME_UNSET, 2_000_000L))
        assertEquals(C.TIME_END_OF_SOURCE, subtitleDiscardPosition(C.TIME_END_OF_SOURCE, 2_000_000L))
    }

    @Test
    fun delayedSampleStreamShiftsReadDataAndSkipsInverselyAndReactsLive() {
        var offsetUs = 500_000L
        val delegate = FakeSampleStream()
        val stream = DelayedSampleStream(delegate) { offsetUs }
        val holder = FormatHolder()

        // Normal buffer read shifts forward by positive offset.
        delegate.nextResult = C.RESULT_BUFFER_READ
        delegate.nextTimeUs = 2_000_000L
        val buf = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(holder, buf, 0))
        assertEquals(2_500_000L, buf.timeUs)

        // Live offset change takes effect immediately on the next read.
        offsetUs = -750_000L
        buf.clear()
        delegate.nextTimeUs = 2_000_000L
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(holder, buf, 0))
        assertEquals(1_250_000L, buf.timeUs)

        // Negative shift clamps at zero.
        buf.clear()
        delegate.nextTimeUs = 200_000L
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(holder, buf, 0))
        assertEquals(0L, buf.timeUs)

        // End-of-stream buffer is left untouched.
        offsetUs = 1_000_000L
        buf.clear()
        delegate.nextResult = C.RESULT_BUFFER_READ
        delegate.nextTimeUs = 3_000_000L
        delegate.nextEndOfStream = true
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(holder, buf, 0))
        assertTrue(buf.isEndOfStream)
        assertEquals(3_000_000L, buf.timeUs)
        delegate.nextEndOfStream = false

        // TIME_UNSET buffer is left untouched.
        buf.clear()
        delegate.nextResult = C.RESULT_BUFFER_READ
        delegate.nextTimeUs = C.TIME_UNSET
        assertEquals(C.RESULT_BUFFER_READ, stream.readData(holder, buf, 0))
        assertEquals(C.TIME_UNSET, buf.timeUs)

        // RESULT_FORMAT_READ is left untouched.
        buf.clear()
        buf.timeUs = 999_000L
        delegate.nextResult = C.RESULT_FORMAT_READ
        assertEquals(C.RESULT_FORMAT_READ, stream.readData(holder, buf, 0))
        assertEquals(999_000L, buf.timeUs)

        // skipData shifts inversely and reacts to live offset changes.
        offsetUs = 500_000L
        assertEquals(4, stream.skipData(2_000_000L))
        assertEquals(1_500_000L, delegate.lastSkipPositionUs)

        offsetUs = -500_000L
        assertEquals(4, stream.skipData(2_000_000L))
        assertEquals(2_500_000L, delegate.lastSkipPositionUs)

        // Metadata forwarding.
        delegate.ready = true
        delegate.streamFlags = SampleStream.FLAG_HAS_PREROLL
        assertTrue(stream.isReady())
        assertEquals(SampleStream.FLAG_HAS_PREROLL, stream.getFlags())
        stream.maybeThrowError()
        assertEquals(1, delegate.throwErrorCalls)
    }

    @Test
    fun mediaPeriodWrapsOnlyTextStreamsReusesRetainedStreamAndGuardsDiscardBuffer() {
        var offsetUs = 2_000_000L
        val videoStream = FakeSampleStream()
        val audioStream = FakeSampleStream()
        val textStreamA = FakeSampleStream()
        val textStreamB = FakeSampleStream()
        val delegate = FakeMediaPeriod(
            onSelect = { selections, mayRetain, streams ->
                for (i in selections.indices) {
                    val sel = selections[i]
                    if (sel == null) {
                        streams[i] = null
                    } else if (streams[i] == null || !mayRetain[i]) {
                        streams[i] = when (sel.trackGroup.type) {
                            C.TRACK_TYPE_VIDEO -> videoStream
                            C.TRACK_TYPE_AUDIO -> audioStream
                            C.TRACK_TYPE_TEXT -> if (sel.trackGroup.id == "text-b") textStreamB else textStreamA
                            else -> null
                        }
                    }
                }
            },
        )
        val period = SubtitleOffsetMediaPeriod(delegate) { offsetUs }

        // Callback receives the wrapper period, never the delegate.
        var preparedPeriod: MediaPeriod? = null
        var continueLoadingPeriod: MediaPeriod? = null
        period.prepare(
            object : MediaPeriod.Callback {
                override fun onPrepared(mediaPeriod: MediaPeriod) {
                    preparedPeriod = mediaPeriod
                }

                override fun onContinueLoadingRequested(source: MediaPeriod) {
                    continueLoadingPeriod = source
                }
            },
            0L,
        )
        delegate.preparedCallback!!.onPrepared(delegate)
        delegate.preparedCallback!!.onContinueLoadingRequested(delegate)
        assertSame(period, preparedPeriod)
        assertSame(period, continueLoadingPeriod)

        val videoSel = FixedTrackSelection(TrackGroup("video", Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()), 0)
        val audioSel = FixedTrackSelection(TrackGroup("audio", Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()), 0)
        val textSelA = FixedTrackSelection(TrackGroup("text-a", Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build()), 0)
        val textSelB = FixedTrackSelection(TrackGroup("text-b", Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build()), 0)

        // First selection wraps only the text track.
        val streams = arrayOfNulls<SampleStream>(3)
        val resetFlags = BooleanArray(3)
        period.selectTracks(
            arrayOf(videoSel, audioSel, textSelA),
            booleanArrayOf(false, false, false),
            streams,
            resetFlags,
            0L,
        )
        assertSame(videoStream, streams[0])
        assertSame(audioStream, streams[1])
        assertTrue(streams[2] is DelayedSampleStream)
        val firstDelayed = streams[2] as DelayedSampleStream
        assertSame(textStreamA, firstDelayed.delegate)

        // Subsequent selectTracks unwraps the existing DelayedSampleStream before delegating and reuses it when retained.
        period.selectTracks(
            arrayOf(videoSel, audioSel, textSelA),
            booleanArrayOf(true, true, true),
            streams,
            resetFlags,
            0L,
        )
        assertSame("delegate must see unwrapped child stream", textStreamA, delegate.lastIncomingStreams[2])
        assertSame("retained text stream must reuse the same DelayedSampleStream", firstDelayed, streams[2])

        // Replacing the text track produces a new DelayedSampleStream wrapping the new child stream.
        period.selectTracks(
            arrayOf(videoSel, audioSel, textSelB),
            booleanArrayOf(true, true, false),
            streams,
            resetFlags,
            0L,
        )
        assertTrue(streams[2] is DelayedSampleStream)
        val secondDelayed = streams[2] as DelayedSampleStream
        assertNotSame(firstDelayed, secondDelayed)
        assertSame(textStreamB, secondDelayed.delegate)

        // Deselecting text clears the slot to null.
        period.selectTracks(
            arrayOf(videoSel, audioSel, null),
            booleanArrayOf(true, true, false),
            streams,
            resetFlags,
            0L,
        )
        assertNull(streams[2])

        // discardBuffer guards positive offsets and leaves negative/zero offsets untouched.
        offsetUs = 2_000_000L
        period.discardBuffer(10_000_000L, true)
        assertEquals(8_000_000L, delegate.lastDiscardPositionUs)
        assertTrue(delegate.lastDiscardToKeyframe)

        offsetUs = -2_000_000L
        period.discardBuffer(10_000_000L, false)
        assertEquals(10_000_000L, delegate.lastDiscardPositionUs)
        assertFalse(delegate.lastDiscardToKeyframe)

        offsetUs = 0L
        period.discardBuffer(10_000_000L, true)
        assertEquals(10_000_000L, delegate.lastDiscardPositionUs)
    }

    @Test
    fun media3EngineUpdatesSubtitleOffsetLiveWithoutRebuildingPlayer() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        try {
            val before = engine.player
            assertEquals(0, engine.subtitleOffsetMs)

            engine.setSubtitleOffsetMs(750)
            assertEquals(750, engine.subtitleOffsetMs)
            assertSame("live subtitle offset update must not rebuild the player", before, engine.player)

            engine.setSubtitleOffsetMs(-1_250)
            assertEquals(-1_250, engine.subtitleOffsetMs)
            assertSame("negative subtitle offset update must not rebuild the player", before, engine.player)

            engine.reconfigure(AppSettings(subtitleOffsetMs = 500))
            assertSame("subtitleOffsetMs change in reconfigure must not rebuild the player", before, engine.player)
        } finally {
            engine.release()
        }
    }

    private class FakeSampleStream : SampleStream {
        var ready = false
        var streamFlags = 0
        var nextResult = C.RESULT_NOTHING_READ
        var nextTimeUs = C.TIME_UNSET
        var nextEndOfStream = false
        var lastSkipPositionUs = C.TIME_UNSET
        var throwErrorCalls = 0

        override fun isReady(): Boolean = ready

        override fun maybeThrowError() {
            throwErrorCalls++
        }

        override fun getFlags(): Int = streamFlags

        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
            if (nextResult == C.RESULT_BUFFER_READ) {
                buffer.timeUs = nextTimeUs
                if (nextEndOfStream) buffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
            }
            return nextResult
        }

        override fun skipData(positionUs: Long): Int {
            lastSkipPositionUs = positionUs
            return 4
        }
    }

    private class FakeMediaPeriod(
        private val onSelect: (Array<out ExoTrackSelection?>, BooleanArray, Array<SampleStream?>) -> Unit,
    ) : MediaPeriod {
        var preparedCallback: MediaPeriod.Callback? = null
        var lastIncomingStreams: Array<SampleStream?> = emptyArray()
        var lastDiscardPositionUs = C.TIME_UNSET
        var lastDiscardToKeyframe = false

        override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
            preparedCallback = callback
        }

        override fun maybeThrowPrepareError() = Unit

        override fun getTrackGroups(): TrackGroupArray = TrackGroupArray.EMPTY

        override fun selectTracks(
            selections: Array<out ExoTrackSelection?>,
            mayRetainStreamFlags: BooleanArray,
            streams: Array<SampleStream?>,
            streamResetFlags: BooleanArray,
            positionUs: Long,
        ): Long {
            lastIncomingStreams = streams.copyOf()
            onSelect(selections, mayRetainStreamFlags, streams)
            return positionUs
        }

        override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
            lastDiscardPositionUs = positionUs
            lastDiscardToKeyframe = toKeyframe
        }

        override fun readDiscontinuity(): Long = C.TIME_UNSET

        override fun seekToUs(positionUs: Long): Long = positionUs

        override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long = positionUs

        override fun getBufferedPositionUs(): Long = 0L

        override fun getNextLoadPositionUs(): Long = 0L

        override fun continueLoading(loadingInfo: LoadingInfo): Boolean = false

        override fun isLoading(): Boolean = false

        override fun reevaluateBuffer(positionUs: Long) = Unit
    }
}

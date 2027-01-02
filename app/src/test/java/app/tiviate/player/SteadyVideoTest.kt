package app.tiviate.player

import android.media.MediaCodec
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class OrderedCodecTest {
    private val END = -100L
    private val FORMAT = -200L
    /** What the decoder gives next: a picture's time in ms, [END] or [FORMAT]; nothing left: "try again later". */
    private val given = ArrayDeque<Long>()
    private var now = 0L
    private var depth = 2

    private val decoder = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MediaCodecAdapter::class.java)) { _, method, args ->
        if (method.name != "dequeueOutputBufferIndex") return@newProxyInstance null
        val info = args[0] as MediaCodec.BufferInfo
        when (val ms = given.removeFirstOrNull()) {
            null -> MediaCodec.INFO_TRY_AGAIN_LATER
            FORMAT -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
            END -> { info.set(0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); 0 }
            else -> { info.set(0, 1, ms * 1_000, 0); 0 }
        }
    } as MediaCodecAdapter
    private val codec = OrderedCodec(decoder, { depth }, { now })

    /** Everything it hands on until it says "try again later". */
    private fun all(): List<Long> = buildList {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = codec.dequeueOutputBufferIndex(info)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return@buildList
            add(if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) FORMAT else if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) END else info.presentationTimeUs / 1_000)
        }
    }

    @Test
    fun latePicturesGoBackToTheirPlace() {
        given += listOf(40L, 80, 0, 120, 200, 240, 160, 280, END)
        assertEquals(listOf(0L, 40, 80, 120, 160, 200, 240, 280, END), all())
    }

    @Test
    fun withNothingToPutInOrderAllPassesStraightThrough() {
        depth = 0
        given += listOf(40L, FORMAT, 0, END)
        assertEquals(listOf(40L, FORMAT, 0, END), all())
    }

    @Test
    fun aNewFormatWaitsForThePicturesBeforeIt() {
        given += listOf(FORMAT, 40L, 0, FORMAT, 80, 120, END)
        assertEquals(listOf(FORMAT, 0L, 40, FORMAT, 80, 120, END), all())
    }

    @Test
    fun aDecoderThatGivesNoMoreGetsItsBuffersBack() {
        given += listOf(40L, 0)
        assertEquals(emptyList<Long>(), all())
        now += 250
        assertEquals(listOf(0L, 40), all())
    }

    @Test
    fun aDecoderWithFewBuffersIsNotKeptWaiting() {
        // Two buffers in all: it gives a picture only when it has got one back.
        var next = 0L
        var out = 0
        val few = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MediaCodecAdapter::class.java)) { _, method, args ->
            when (method.name) {
                "dequeueOutputBufferIndex" -> if (out == 2) MediaCodec.INFO_TRY_AGAIN_LATER else { out++; (args[0] as MediaCodec.BufferInfo).set(0, 1, next++ * 40_000, 0); 0 }
                "releaseOutputBuffer" -> { out--; null }
                else -> null
            }
        } as MediaCodecAdapter
        val c = OrderedCodec(few, { 2 }, { now })
        var shown = 0
        for (t in 0L until 10_000 step 10) {
            now = t
            if (c.dequeueOutputBufferIndex(MediaCodec.BufferInfo()) < 0) continue
            c.releaseOutputBuffer(0, true)
            shown++
        }
        assertTrue("$shown pictures in 10 s", shown > 500)
    }

    /** Six reports on 1.6.4 (749 to 869): it gave its few buffers at once, then nothing for 200 ms, and most pictures came too late. */
    @Test
    fun aDecoderSlowToUseItsBuffersAgainIsNotKeptWaiting() {
        val free = ArrayDeque(listOf(0L, 0L, 0L)) // when each buffer can hold a picture again
        var next = 0L
        val few = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(MediaCodecAdapter::class.java)) { _, method, args ->
            when (method.name) {
                "dequeueOutputBufferIndex" -> if ((free.firstOrNull() ?: Long.MAX_VALUE) > now) MediaCodec.INFO_TRY_AGAIN_LATER
                    else { free.removeFirst(); (args[0] as MediaCodec.BufferInfo).set(0, 1, next++ * 40_000, 0); 0 }
                "releaseOutputBuffer" -> { free += now + 30; null }
                else -> null
            }
        } as MediaCodecAdapter
        val c = OrderedCodec(few, { 4 }, { now })
        var shown = 0
        for (t in 0L until 10_000 step 10) {
            now = t
            if (c.dequeueOutputBufferIndex(MediaCodec.BufferInfo()) < 0) continue
            c.releaseOutputBuffer(0, true)
            shown++
        }
        assertTrue("$shown pictures in 10 s", shown > 250)
    }

    @Test
    fun aSeekForgetsWhatWasKept() {
        given += listOf(40L, 0)
        all()
        codec.flush()
        given += listOf(9_000L, END)
        assertEquals(listOf(9_000L, END), all())
    }

    @Test
    fun theDepthMayGrowAndShrinkWhilePlaying() {
        depth = 0
        given += listOf(0L, 40)
        assertEquals(listOf(0L, 40), all())
        depth = 2
        given += listOf(120L, 160, 80)
        assertEquals(listOf(80L), all())
        depth = 0
        given += listOf(200L)
        assertEquals(listOf(120L, 160, 200), all())
    }
}

class BitrateMeterTest {
    @Test
    fun burstsDoNotCountAsMore() {
        // HLS: 4 s of a 5 Mbit/s channel at once, then nothing for 4 s.
        val m = BitrateMeter()
        assertNull(m.onSample(9_000_000, 0))
        var kbps: Int? = null
        for (i in 1..10) kbps = m.onSample(2_500_000, i * 4_000L)
        assertEquals(5_000, kbps)
    }

    @Test
    fun nothingIsSaidTooSoonOrOfNothing() {
        val m = BitrateMeter()
        m.onSample(0, 0)
        assertNull(m.onSample(2_500_000, 4_000))
        m.reset()
        assertNull(m.onSample(0, 4_000))
        assertNull(m.onSample(0, 40_000))
    }
}

class AnswerWatchTest {
    @Test
    fun aThreadThatAnswersIsFine() {
        val w = AnswerWatch()
        for (t in 0L..60_000 step 250) assertFalse(w.onSample(t) { it() })
        assertEquals(0, w.silentMs(60_000))
    }

    @Test
    fun aHungOneIsToldOnceAndThenAfresh() {
        val w = AnswerWatch()
        val told = (0L..11_000 step 250).filter { t -> w.onSample(t) {} }
        assertEquals(listOf(6_000L), told)
    }

    @Test
    fun aLateAnswerIsAnAnswer() {
        val w = AnswerWatch()
        var answer: () -> Unit = {}
        w.onSample(0) { answer = it }
        assertEquals(5_000, w.silentMs(5_000))
        answer()
        assertEquals(0, w.silentMs(5_000))
        assertFalse(w.onSample(6_000) { it() })
        assertTrue(w.silentMs(7_000) == 0L)
    }

    /** Report 703: slow at its first start, but its tracks and decoder had just been told. */
    @Test
    fun aThreadHeardFromInAnotherWayIsNotHung() {
        val w = AnswerWatch()
        assertFalse(w.onSample(0) {})
        w.reset()
        assertFalse(w.onSample(6_000) {})
        assertEquals(0, w.silentMs(6_000))
    }
}

class LatePictureTest {
    /** GitHub #224, 1.6.3: a decoder slower than 25 pictures a second was never let catch up, and played in slow motion. */
    @Test
    fun aPictureHalfASecondLateIsLeftToMedia3() {
        assertTrue("a little late, 40 ms after the last one", showThoughLate(-100_000, 50_000))
        assertFalse("the last one was just shown", showThoughLate(-100_000, 20_000))
        assertFalse("in time", showThoughLate(-10_000, 50_000))
        assertFalse("so late that Media3 goes on at the next key frame", showThoughLate(-600_000, 50_000))
    }

    @Test
    fun aNewSizeGetsANewDecoderOnTheChipsThatNeedIt() {
        assertTrue(listOf("c2.amlogic.avc.decoder", "OMX.amlogic.avc.decoder.awesome2", "OMX.Nvidia.h264.decode", "c2.android.avc.decoder").all(::needsNewDecoderForSize))
        assertTrue(listOf("OMX.MTK.VIDEO.DECODER.AVC", "c2.mtk.avc.decoder", "OMX.rk.video_decoder.avc").none(::needsNewDecoderForSize))
    }
}

class OwnRefreshTest {
    private val refresh = OwnRefresh()

    /** The refreshes (counted from 0) that pictures meant for [wanted] go to on a screen of 60 Hz; null: left out. */
    private fun shown(vararg wanted: Int, ns: Long = 16_666_667L) = wanted.map { w -> refresh.place(1_000_000_000L + w * ns, ns)?.let { ((it - 1_000_000_000L + ns / 2) / ns).toInt() } }

    /** Report 634: both halves of an interlaced picture had the same time. 25 of them a second at 60 Hz are 2 or 3 refreshes apart. */
    @Test
    fun theSecondOfTwoWithTheSameTimeTakesTheNextRefresh() {
        assertEquals(listOf(0, 1, 2, 3, 5, 6, 7, 8), shown(0, 0, 2, 2, 5, 5, 7, 7))
    }

    /** Reports 622, 625: now and then two fall together, and the next refresh is free. */
    @Test
    fun oneThatFallsOnTheLastOnesRefreshMovesOn() {
        assertEquals(listOf(0, 1, 2, 3, 4), shown(0, 1, 1, 3, 4))
    }

    /** 120 pictures a second on 60 Hz: half of them still go, and the picture never falls behind by more than one refresh. */
    @Test
    fun thoseTheScreenHasNoRoomForAreLeftOut() {
        val wanted = (0 until 60).flatMap { listOf(it, it) }
        val at = shown(*wanted.toIntArray())
        assertEquals("the 60 refreshes, and the one it is behind", 61, at.count { it != null })
        assertTrue(at.filterNotNull().zipWithNext().all { (a, b) -> b == a + 1 })
        wanted.zip(at).forEach { (w, a) -> assertTrue("$w at $a", a == null || a - w in 0..1) }
    }

    @Test
    fun anotherPlaceInTheStreamStartsAfresh() {
        shown(100, 101)
        assertEquals(listOf(null, 3, 4), shown(2, 3, 4))
        refresh.reset()
        assertEquals(listOf(1, 2), shown(1, 2))
    }

    /** A screen that doesn't say how fast it is: as Media3 does it. */
    @Test
    fun withoutTheScreensRateOnlyTheSameTimeIsLeftOut() {
        assertEquals(5L, refresh.place(5, 0))
        assertNull(refresh.place(5, 0))
        assertEquals(6L, refresh.place(6, 0))
    }
}

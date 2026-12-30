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
}

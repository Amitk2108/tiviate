package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.BufferPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reports 661, 680, 707: channels that stopped for 20 s with "18 to 31 s loaded" and nothing to play. */
@RunWith(AndroidJUnit4::class)
class RealBufferTest {
    @Test
    fun whatIsntThereDoesntKeepTheRestFromLoading() {
        val control = RealLoadControl(BufferPreset.MEDIUM, 64 shl 20)
        val player = PlayerId("test")
        val timeline = SinglePeriodTimeline(C.TIME_UNSET, false, true, true, null, MediaItem.fromUri("http://tv.example/a.m3u8"))
        val period = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        fun goesOn(loadedMs: Long) = control.shouldContinueLoading(LoadControl.Parameters(player, timeline, period, 0, loadedMs * 1_000, 1f, true, true, C.TIME_UNSET, C.TIME_UNSET))
        control.onPrepared(player)
        assertTrue(goesOn(1_000))
        assertFalse("as much as the setting wants", goesOn(41_000))
        assertFalse("and no more until little is left", goesOn(24_000))
        control.untrueMs = 24_000 // the decoders got nothing of it
        assertTrue(goesOn(24_000))
        assertTrue(goesOn(50_000))
        assertFalse("the setting's limit counts from there", goesOn(65_000))
        control.untrueMs = 0
        assertFalse(goesOn(24_000))
    }

    @Test
    fun aStopIsSeenOnceWhenTheDecodersGetNothing() {
        val w = EmptyBufferWatch()
        fun seen(vararg given: Int) = given.count { w.onSample(true, it) }
        assertEquals("they still get some", 0, seen(10, 11, 12, 13, 14, 15))
        assertEquals("three seconds without any, once", 1, seen(15, 15, 15, 15, 15, 15))
        w.onSample(false, 15)
        assertEquals("not while it plays", 0, seen(16, 16, 16))
        assertEquals(1, seen(16, 16))
    }
}

package app.tiviate.player;

import static org.junit.Assert.*;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import androidx.media3.common.audio.AudioProcessor.StreamMetadata;
import androidx.media3.common.util.UnstableApi;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.runner.RunWith;

@UnstableApi
@RunWith(AndroidJUnit4.class)
public class StereoUpmixTest {
    private static final AudioFormat STEREO = new AudioFormat(48000, 2, C.ENCODING_PCM_16BIT);
    private static final int DELAY_FRAMES = 720; // 15 ms at 48 kHz
    private int rearPercent = 85;
    private StereoUpmix processor = new StereoUpmix(false, () -> rearPercent, rate -> rate == 48000);

    private void start() throws Exception {
        assertEquals(new AudioFormat(48000, 6, C.ENCODING_PCM_16BIT), processor.configure(STEREO));
        processor.flush(StreamMetadata.DEFAULT);
    }

    private static ByteBuffer signal(int frames, int left, int right) {
        ByteBuffer b = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < frames; i++) b.putShort((short) left).putShort((short) right);
        b.flip();
        return b;
    }

    private ByteBuffer mix(ByteBuffer b) {
        processor.queueInput(b);
        assertFalse(b.hasRemaining());
        return processor.getOutput();
    }

    @Test public void bypassesNonStereoUnsupportedRoutesAndFormats() throws Exception {
        for (int channels : new int[]{1, 4, 6, 8}) {
            assertSame(AudioFormat.NOT_SET, processor.configure(new AudioFormat(48000, channels, C.ENCODING_PCM_16BIT)));
        }
        assertSame(AudioFormat.NOT_SET, processor.configure(new AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT)));
        assertSame(AudioFormat.NOT_SET, processor.configure(new AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)));
        assertFalse(processor.isActive());
    }

    @Test public void commonSignalReachesBothRearsAfterTheDelay() throws Exception {
        start();
        ByteBuffer out = mix(signal(2000, 16000, 16000));
        assertEquals(24000, out.remaining());
        for (int i = 0; i < 2000; i++) {
            assertEquals(out.getShort(), out.getShort());
            assertTrue(out.getShort() > 0);
            short lfe = out.getShort();
            if (i > 1000) assertTrue(lfe > 1000 && lfe < 6000);
            int expectedRear = i < DELAY_FRAMES ? 0 : 8000;
            assertEquals(expectedRear, out.getShort());
            assertEquals(expectedRear, out.getShort());
        }
    }

    @Test public void fullStereoMirrorsCommentaryImmediatelyAndTracksLiveLevel() throws Exception {
        processor = new StereoUpmix(true, () -> rearPercent, rate -> rate == 48000);
        start();
        ByteBuffer speech = mix(signal(1, 10000, 10000));
        assertEquals(6800, speech.getShort(0));
        assertEquals(6000, speech.getShort(4));
        assertEquals(5780, speech.getShort(8));
        assertEquals(5780, speech.getShort(10));
        for (int level : new int[]{50, 84, 85, 100, 0, 115}) {
            rearPercent = level;
            int expected = Math.max(50, Math.min(100, level));
            ByteBuffer stereo = mix(signal(1, 32767, -32768));
            assertEquals(stereo.getShort(0) * expected / 100, stereo.getShort(8));
            assertEquals(stereo.getShort(2) * expected / 100, stereo.getShort(10));
        }
    }

    @Test public void fullStereoKeepsChannelsSeparateAcrossPartialFrames() throws Exception {
        processor = new StereoUpmix(true, () -> rearPercent, rate -> rate == 48000);
        start();
        ByteBuffer input = signal(1, 0, -10000);
        input.limit(3);
        assertFalse(mix(input).hasRemaining());
        input.limit(4);
        ByteBuffer out = mix(input);
        assertEquals(0, out.getShort(8));
        assertEquals(-5780, out.getShort(10));
    }

    @Test public void leftAndRightStayOnTheirOwnSide() throws Exception {
        start();
        ByteBuffer left = mix(signal(DELAY_FRAMES + 1, 32767, 0));
        assertTrue(left.getShort() > 0);
        assertEquals(0, left.getShort());
        assertEquals(16383, left.getShort(DELAY_FRAMES * 12 + 8));
        assertEquals(0, left.getShort(DELAY_FRAMES * 12 + 10));

        ByteBuffer right = mix(signal(DELAY_FRAMES + 1, 0, -32768));
        assertEquals(0, right.getShort());
        assertTrue(right.getShort() < 0);
        assertEquals(0, right.getShort(DELAY_FRAMES * 12 + 8));
        assertEquals(-16384, right.getShort(DELAY_FRAMES * 12 + 10));
    }

    @Test public void oppositeChannelsSurviveBufferBoundaryAndLeaveCentreSilent() throws Exception {
        start();
        ByteBuffer first = mix(signal(500, 30000, -30000));
        assertEquals(0, first.getShort(8));
        assertEquals(0, first.getShort(10));
        ByteBuffer out = mix(signal(500, 30000, -30000));
        out.position(out.limit() - 12);
        assertTrue(out.getShort() > 0);
        assertTrue(out.getShort() < 0);
        assertEquals(0, out.getShort());
        assertEquals(0, out.getShort());
        assertTrue(out.getShort() > 0);
        assertTrue(out.getShort() < 0);
    }

    @Test public void rearsFollowTheirOwnInputAtHalfGainAcrossRingWraps() throws Exception {
        start();
        int frames = 3 * DELAY_FRAMES + 1;
        ByteBuffer input = signal(frames, 0, 0);
        for (int n = 0; n < frames; n++) {
            input.putShort(n * 4, (short) (13 * n - 7001));
            input.putShort(n * 4 + 2, (short) (12001 - 17 * n));
        }
        ByteBuffer out = mix(input);
        for (int n = 0; n < frames - DELAY_FRAMES; n++) {
            int rear = (n + DELAY_FRAMES) * 12 + 8;
            assertEquals((short) (input.getShort(n * 4) * 0.5f), out.getShort(rear));
            assertEquals((short) (input.getShort(n * 4 + 2) * 0.5f), out.getShort(rear + 2));
        }
    }

    @Test public void flushClearsHistoryAndResetDisablesProcessing() throws Exception {
        start();
        mix(signal(2000, -32768, 0));
        processor.flush(StreamMetadata.DEFAULT);
        ByteBuffer silence = mix(signal(1500, 0, 0));
        while (silence.hasRemaining()) assertEquals(0, silence.getShort());
        processor.queueEndOfStream();
        assertTrue(processor.isEnded());
        processor.reset();
        assertFalse(processor.isActive());
    }

    @Test public void bassRejectsHighFrequencies() throws Exception {
        start();
        ByteBuffer input = signal(2000, 20000, 20000);
        for (int i = 1; i < 2000; i += 2) {
            input.putShort(i * 4, (short) -20000).putShort(i * 4 + 2, (short) -20000);
        }
        ByteBuffer out = mix(input);
        assertTrue(Math.abs(out.getShort(out.limit() - 6)) < 10);
    }

    @Test public void splitFramesAndOffsetsMatchContiguousInput() throws Exception {
        start();
        ByteBuffer whole = mix(signal(1200, 31000, -22000));
        byte[] expected = new byte[whole.remaining()];
        whole.get(expected);
        processor.flush(StreamMetadata.DEFAULT);
        ByteBuffer input = signal(1201, 31000, -22000);
        input.position(4);
        int end = input.limit();
        ByteBuffer actual = ByteBuffer.allocate(expected.length);
        for (int limit = 5; limit < end; limit += 137) {
            input.limit(limit);
            actual.put(mix(input));
        }
        input.limit(end);
        actual.put(mix(input));
        assertEquals(expected.length, actual.position());
        assertArrayEquals(expected, actual.array());
    }
}

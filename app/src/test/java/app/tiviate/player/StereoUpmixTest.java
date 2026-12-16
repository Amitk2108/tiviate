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
    private final StereoUpmix processor = new StereoUpmix(rate -> rate == 48000);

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

    @Test public void commonSignalHasCentreAndBassWithoutRearLeakage() throws Exception {
        start();
        ByteBuffer out = mix(signal(2000, 16000, 16000));
        assertEquals(24000, out.remaining());
        for (int i = 0; i < 2000; i++) {
            assertEquals(out.getShort(), out.getShort());
            assertTrue(out.getShort() > 0);
            short lfe = out.getShort();
            if (i > 1000) assertTrue(lfe > 1000 && lfe < 6000);
            assertEquals(0, out.getShort());
            assertEquals(0, out.getShort());
        }
    }

    @Test public void leftAndRightStayOnTheirOwnSide() throws Exception {
        start();
        ByteBuffer left = mix(signal(1, 32767, 0));
        assertTrue(left.getShort() > 0);
        assertEquals(0, left.getShort());
        ByteBuffer right = mix(signal(1, 0, -32768));
        assertEquals(0, right.getShort());
        assertTrue(right.getShort() < 0);
    }

    @Test public void differenceSurvivesBufferBoundaryAndLeavesCentreSilent() throws Exception {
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

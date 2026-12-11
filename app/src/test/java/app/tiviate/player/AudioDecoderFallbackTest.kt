package app.tiviate.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #88 (Fire TV Stick 4K Max): channels with MPEG Layer 2 sound didn't play; the box's own decoder fails on it. */
@RunWith(AndroidJUnit4::class)
class AudioDecoderFallbackTest {
    private fun rendererError(mime: String) = ExoPlaybackException.createForRenderer(
        IllegalStateException("decoder init failed"), "MediaCodecRenderer", 1,
        Format.Builder().setSampleMimeType(mime).build(), C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    )

    /** Raima (TOX3, report #166): HD channels that never opened; their HLS playlist describes other tracks than the stream has. */
    @Test
    fun anHlsPlaylistThatMisdescribesItsTracksIsReadFromTheStream() {
        val mismatch = PlaybackException("x", IllegalStateException("Unable to bind a sample queue to TrackGroup with MIME type video/hevc."), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        assertTrue(hlsTracksMismatch(mismatch))
        assertFalse(hlsTracksMismatch(PlaybackException("x", java.io.IOException("Response code: 403"), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)))
    }

    @Test
    fun aSoundDecoderThatFailsIsSwappedForTheSoftwareOne() {
        assertTrue(audioDecoderFailed(rendererError(MimeTypes.AUDIO_MPEG_L2)))
        assertFalse("the picture's decoder isn't the sound's", audioDecoderFailed(rendererError(MimeTypes.VIDEO_H264)))
        assertFalse("a network error isn't a decoder's", audioDecoderFailed(PlaybackException("x", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
    }
}

package app.tiviate.player.subtitle

import android.graphics.Bitmap
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.SimpleSubtitleDecoder
import androidx.media3.extractor.text.Subtitle
import androidx.media3.extractor.text.SubtitleDecoder
import androidx.media3.extractor.text.SubtitleDecoderException
import androidx.media3.exoplayer.text.SubtitleDecoderFactory
import app.tiviate.core.subtitle.DvbSubtitle
import app.tiviate.core.subtitle.DvbSubtitleParser

/**
 * Media3 decoder for DVB subtitles (ETSI EN 300 743), the bitmap subtitle track
 * MPEG-TS providers send as a separate PID.
 *
 * The composition itself runs in `core` ([DvbSubtitleParser], unit-tested on the
 * JVM); this adapter only turns the resulting ARGB page into a [Cue] bitmap.
 * Media3 has no built-in DVB decoder, so [DvbSubtitleDecoderFactory] and this
 * class are what make those tracks renderable.
 */
@UnstableApi
class DvbSubtitleDecoder : SimpleSubtitleDecoder(TAG) {

    private val parser = DvbSubtitleParser()
    private var lastPage: DvbSubtitle? = null
    private var positionUs = C.TIME_UNSET

    override fun setPositionUs(positionUs: Long) {
        this.positionUs = positionUs
    }

    @Throws(SubtitleDecoderException::class)
    override fun decode(data: ByteArray, length: Int, reset: Boolean): Subtitle {
        if (reset) {
            parser.reset()
            lastPage = null
        }
        val bytes = if (length == data.size) data else data.copyOf(length)
        val page = try {
            parser.parse(bytes)
        } catch (e: RuntimeException) {
            throw SubtitleDecoderException(e)
        } ?: lastPage ?: return EventSubtitle(emptyList(), C.TIME_UNSET)
        lastPage = page
        val eventTimeUs = positionUs.takeIf { it != C.TIME_UNSET } ?: 0
        if (page.bitmap.isBlank()) {
            // A page composition with no regions clears the subtitle.
            return EventSubtitle(emptyList(), eventTimeUs)
        }
        val bitmap = Bitmap.createBitmap(page.bitmap.width, page.bitmap.height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(page.bitmap.argb, 0, page.bitmap.width, 0, 0, page.bitmap.width, page.bitmap.height)
        val cue = Cue.Builder()
            .setBitmap(bitmap)
            // The bitmap is already laid out on the full display, so anchor it
            // to the top-left and let it cover the video area.
            .setPosition(0f)
            .setPositionAnchor(Cue.ANCHOR_TYPE_START)
            .setLine(0f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_START)
            .build()
        return EventSubtitle(listOf(cue), eventTimeUs)
    }

    /** One event: the cues stay until the next decoded page replaces them. */
    private class EventSubtitle(private val cues: List<Cue>, private val eventTimeUs: Long) : Subtitle {
        override fun getEventTimeCount(): Int = 1
        override fun getEventTime(index: Int): Long = eventTimeUs
        override fun getNextEventTimeIndex(timeUs: Long): Int = if (eventTimeUs > timeUs) 0 else C.INDEX_UNSET
        override fun getCues(timeUs: Long): List<Cue> = cues
    }

    private companion object {
        const val TAG = "DvbSubtitleDecoder"
    }
}

/**
 * A [SubtitleDecoderFactory] that adds DVB subtitle support to the default set,
 * for use with a [androidx.media3.exoplayer.text.TextRenderer].
 */
@UnstableApi
class DvbSubtitleDecoderFactory : SubtitleDecoderFactory {
    override fun supportsFormat(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.APPLICATION_DVBSUBS ||
            SubtitleDecoderFactory.DEFAULT.supportsFormat(format)

    override fun createDecoder(format: Format): SubtitleDecoder =
        if (format.sampleMimeType == MimeTypes.APPLICATION_DVBSUBS) {
            DvbSubtitleDecoder()
        } else {
            SubtitleDecoderFactory.DEFAULT.createDecoder(format)
        }
}

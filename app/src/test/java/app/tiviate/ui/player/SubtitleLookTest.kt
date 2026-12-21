package app.tiviate.ui.player

import android.graphics.Color
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.SubtitleBackground
import app.tiviate.data.SubtitlePosition
import app.tiviate.data.SubtitleSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #165: Tiviate's own subtitle size, height and box, over the TV's caption setting. */
@RunWith(AndroidJUnit4::class)
class SubtitleLookTest {

    @Test
    fun theTvsOwnCaptionSettingStaysTheDefault() {
        val s = AppSettings()
        assertEquals(SubtitleSize.TV, s.subtitleSize)
        assertEquals(SubtitlePosition.BOTTOM, s.subtitlePosition)
        assertEquals(SubtitleBackground.TV, s.subtitleBackground)
        assertNull(captionStyle(SubtitleBackground.TV))
        assertEquals("the bottom is Media3's own", SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION, SubtitlePosition.BOTTOM.bottomFraction)
        assertEquals("Medium is Media3's own size", SubtitleView.DEFAULT_TEXT_SIZE_FRACTION, SubtitleSize.MEDIUM.fraction)
    }

    @Test
    fun aChosenBoxReplacesTheChannelsOwn() {
        captionStyle(SubtitleBackground.NONE)!!.let {
            assertEquals(Color.TRANSPARENT, it.backgroundColor)
            assertEquals("readable without a box", CaptionStyleCompat.EDGE_TYPE_OUTLINE, it.edgeType)
        }
        assertEquals(Color.BLACK, captionStyle(SubtitleBackground.BLACK)!!.backgroundColor)
        val alpha = Color.alpha(captionStyle(SubtitleBackground.SEE_THROUGH)!!.backgroundColor)
        assertTrue("see-through: $alpha", alpha in 1..254)
        val sizes = SubtitleSize.entries.mapNotNull { it.fraction }
        assertEquals("each size bigger than the last", sizes.sorted(), sizes)
        // Applies on a real view, every combination.
        val view = SubtitleView(ApplicationProvider.getApplicationContext())
        for (size in SubtitleSize.entries) for (pos in SubtitlePosition.entries) for (bg in SubtitleBackground.entries) view.applyLook(size, pos, bg)
    }
    /** GitHub #165: "Higher" lifts every subtitle (WebVTT and closed captions place their own lines), and the lift follows the size. */
    @Test
    fun higherLiftsTheWholeSubtitleLayer() {
        val view = androidx.media3.ui.SubtitleView(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        view.layout(0, 0, 1920, 1080)
        view.applyLook(SubtitleSize.TV, SubtitlePosition.HIGHER, SubtitleBackground.TV)
        org.junit.Assert.assertEquals(-(0.26f - 0.08f) * 1080, view.translationY, 0.5f)
        view.layout(0, 0, 960, 540) // the guide's preview
        org.junit.Assert.assertEquals(-(0.26f - 0.08f) * 540, view.translationY, 0.5f)
        view.applyLook(SubtitleSize.TV, SubtitlePosition.BOTTOM, SubtitleBackground.TV)
        org.junit.Assert.assertEquals(0f, view.translationY, 0.01f)
    }
}

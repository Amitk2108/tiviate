package app.tiviate.ui.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** GitHub #89: the guide's titles re-wrapped on every frame while scrolling, and slivers showed a lone "…". */
class GuideTilesTest {
    private val min = 60_000L
    private val window = 120 * min

    @Test
    fun aTileKeepsItsSizeWhileTheGuideScrolls() {
        // 16:15–16:45, the view starting at 16:00, then scrolled to 16:10 and 16:20.
        val a = blockPlace(startMs = 15 * min, stopMs = 45 * min, viewStartMs = 0, windowMs = window)
        val b = blockPlace(startMs = 15 * min, stopMs = 45 * min, viewStartMs = 10 * min, windowMs = window)
        val c = blockPlace(startMs = 15 * min, stopMs = 45 * min, viewStartMs = 20 * min, windowMs = window)
        assertEquals("same width, so the title is laid out once", a.width, b.width, 0f)
        assertEquals(a.width, c.width, 0f)
        assertEquals(0f, b.hidden, 0f)
        assertEquals("the part scrolled away on the left: the title moves along it", 5f / 120, c.hidden, 1e-6f)
        assertEquals(25f / 120, c.visible, 1e-6f)
        assertEquals(-5f / 120, c.start, 1e-6f)
    }

    /** Reports 385, 386: an entry of weeks was laid out millions of pixels wide and crashed the guide. */
    @Test
    fun aProgrammeOfWeeksIsLaidOutAtMostTwoWindowsPastTheView() {
        val p = blockPlace(startMs = -20 * 24 * 60 * min, stopMs = 30 * 24 * 60 * min, viewStartMs = 0, windowMs = window)
        assertEquals(-2f, p.start, 1e-6f)
        assertEquals(5f, p.width, 1e-6f)
        assertEquals("the view is all of it", 1f, p.visible, 1e-6f)
        assertEquals("the title follows the left edge", 2f, p.hidden, 1e-6f)
    }

    @Test
    fun aSliverShowsNoTitle() {
        assertFalse(showsTitle(visibleDp = 20f))
        assertTrue(showsTitle(visibleDp = 80f))
    }
}

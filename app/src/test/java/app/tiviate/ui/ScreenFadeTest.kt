package app.tiviate.ui

import androidx.compose.animation.core.Animatable
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenFadeTest {
    /**
     * Sam's dim screens: a fade was cut short at 60 % (the screen changed before it ended, e.g. at start-up
     * before the saved settings loaded), then the next screen came with Animations off and left it there.
     */
    @Test
    fun aFadeCutShortEndsFullyVisibleWhenAnimationsAreOff() = runTest {
        val fade = Animatable(0.6f)
        fadeInScreen(fade, animate = false)
        assertEquals(1f, fade.value)
    }
}

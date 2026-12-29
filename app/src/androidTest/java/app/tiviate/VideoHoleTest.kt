package app.tiviate

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.ui.player.backgroundWithHole
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #210: on a phone, Search starts below the status bar and its background covered the top of the video. */
@RunWith(AndroidJUnit4::class)
class VideoHoleTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun theHoleIsWhereTheVideoIsWhenTheScreenStartsLower() {
        rule.setContent {
            // A screen 60 dp down (the status bar); the video's place is given in the window's coordinates, from 60 to 120 dp.
            val hole = with(androidx.compose.ui.platform.LocalDensity.current) { Rect(0f, 60.dp.toPx(), 200.dp.toPx(), 120.dp.toPx()) }
            Box(Modifier.size(200.dp).background(Color.Green).testTag("root")) {
                Box(Modifier.padding(top = 60.dp).fillMaxSize().backgroundWithHole(Color.Red, { hole }))
            }
        }
        val pixels = rule.onNodeWithTag("root").captureToImage().toPixelMap()
        val x = pixels.width / 2
        fun at(dp: Int) = pixels[x, with(rule.density) { dp.dp.toPx().toInt() }]
        assertEquals("the video's top shows through", Color.Green, at(65))
        assertEquals("the video's bottom shows through", Color.Green, at(115))
        assertEquals("the screen below the video keeps its background", Color.Red, at(125))
    }
}

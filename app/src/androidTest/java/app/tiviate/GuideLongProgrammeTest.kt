package app.tiviate

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.ui.guide.FocusBlock
import app.tiviate.ui.guide.GuideRow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #98: a programme longer than the guide's window was squeezed to the strip's width, leaving a blank block. */
@RunWith(AndroidJUnit4::class)
class GuideLongProgrammeTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun aProgrammeLongerThanTheWindowReachesTheEndOfTheRow() {
        val min = 60_000L
        val film = ProgrammeEntity(id = 1, sourceId = 1, epgRef = "a", startMs = 0, stopMs = 240 * min, title = "Long film", generation = 0)
        rule.setContent {
            Box(Modifier.width(400.dp)) {
                GuideRow(
                    channel = null, programmes = listOf(film), viewStartMs = 60 * min, windowMs = 90 * min, nowMs = 0,
                    stripWidth = 300.dp, isPlaying = false, showNumber = false, focused = FocusBlock(0, 240 * min, film),
                    channelWidth = 100.dp,
                )
            }
        }
        // It began an hour before the view and ends 2.5 hours after it: the tile runs past the row's right edge.
        val tile = rule.onNodeWithTag("guide_focused", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("tile ends at ${tile.right}", tile.right > 400.dp)
    }
}

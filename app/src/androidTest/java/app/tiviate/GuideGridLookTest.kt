package app.tiviate

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.guide.FocusBlock
import app.tiviate.ui.guide.GuideHeader
import app.tiviate.ui.guide.GuideRow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The guide grid redesign (option 1): one quiet "No guide" row, and the time now in a bubble over the now line. */
@RunWith(AndroidJUnit4::class)
class GuideGridLookTest {
    @get:Rule
    val rule = createComposeRule()

    private val min = 60_000L
    private val channel = ChannelEntity(
        playlistId = 1, stableKey = "k", number = 178, name = "312 Kino", groupName = "Movies", logoUrl = null, streamUrl = "s",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
        catchupDays = null, sortIndex = 1, syncStamp = 1,
    )
    private val slots = (0 until 4).map { FocusBlock(it * 30 * min, (it + 1) * 30 * min, null) }

    @Test
    fun aChannelWithNoGuideShowsOneQuietRow() {
        rule.setContent {
            Box(Modifier.width(800.dp)) {
                GuideRow(
                    channel = channel, programmes = emptyList(), emptyBlocks = slots, viewStartMs = 0, windowMs = 120 * min, nowMs = 11 * min,
                    stripWidth = 550.dp, isPlaying = false, showNumber = true, focused = null,
                )
            }
        }
        rule.onAllNodesWithText("No guide", substring = true).assertCountEquals(1)
        rule.onAllNodesWithText("No information").assertCountEquals(0)
    }

    @Test
    fun aRowStillLoadingSaysNothing() {
        rule.setContent {
            Box(Modifier.width(800.dp)) {
                GuideRow(
                    channel = channel, programmes = emptyList(), emptyBlocks = slots, viewStartMs = 0, windowMs = 120 * min, nowMs = 11 * min,
                    stripWidth = 550.dp, isPlaying = false, showNumber = true, focused = null, guideLoaded = false,
                )
            }
        }
        rule.onAllNodesWithText("No guide", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("No information").assertCountEquals(0)
    }

    @Test
    fun aChannelWithAnArchiveKeepsItsHalfHourSlots() {
        rule.setContent {
            Box(Modifier.width(800.dp)) {
                GuideRow(
                    channel = channel.copy(catchupType = "xc"), programmes = emptyList(), emptyBlocks = slots, viewStartMs = 0, windowMs = 120 * min,
                    nowMs = 11 * min, stripWidth = 550.dp, isPlaying = false, showNumber = true, focused = null,
                )
            }
        }
        rule.onAllNodesWithText("No guide", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("No information").assertCountEquals(4)
    }

    @Test
    fun theSelectedRowShowsItsSlotOnceTheViewerMovesOffNow() {
        rule.setContent {
            Box(Modifier.width(800.dp)) {
                GuideRow(
                    channel = channel, programmes = emptyList(), emptyBlocks = slots, viewStartMs = 0, windowMs = 120 * min, nowMs = 11 * min,
                    stripWidth = 550.dp, isPlaying = false, showNumber = true, focused = slots[2],
                )
            }
        }
        rule.onAllNodesWithText("No guide", substring = true).assertCountEquals(0)
        rule.onNodeWithTag("guide_focused", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aShowOnNowSaysHowLongIsLeft() {
        val film = app.tiviate.data.db.ProgrammeEntity(id = 1, sourceId = 1, epgRef = "a", startMs = -10 * min, stopMs = 105 * min, title = "Top Gun", generation = 0)
        rule.setContent {
            Box(Modifier.width(800.dp)) {
                GuideRow(
                    channel = channel, programmes = listOf(film), viewStartMs = 0, windowMs = 120 * min, nowMs = 11 * min,
                    stripWidth = 550.dp, isPlaying = false, showNumber = true, focused = null,
                )
            }
        }
        rule.onNodeWithText("1 h 34 min left", substring = true, useUnmergedTree = true).assertExists()
    }

    @Test
    fun theSelectedNoGuideRowIsTheFocusedTile() {
        rule.setContent {
            Box(Modifier.width(800.dp)) {
                GuideRow(
                    channel = channel, programmes = emptyList(), emptyBlocks = slots, viewStartMs = 0, windowMs = 120 * min, nowMs = 11 * min,
                    stripWidth = 550.dp, isPlaying = true, showNumber = true, focused = slots[0],
                )
            }
        }
        rule.onNodeWithTag("guide_focused", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("guide_playing", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aDraggedViewKeepsItsLabelsOnTheHalfHours() {
        val start = 19 * 60 * min + 37 * min // a drag stopped at 7:37
        var label = { _: Long -> "" }
        rule.setContent {
            val times = listOf(start, start + 23 * min).associateWith { formatTime(it) }
            label = { times.getValue(it) }
            Box(Modifier.width(800.dp)) { GuideHeader(start, 120 * min, 30 * min, 550.dp, "Today") }
        }
        fun placed(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }
        assertEquals(0, placed(label(start)))
        assertEquals(1, placed(label(start + 23 * min))) // 8:00
    }

    @Test
    fun theTimeNowCoversTheSlotLabelUnderIt() {
        val start = 19 * 60 * min + 30 * min // a half hour, so the labels are 7:30, 8:00, 8:30, 9:00
        var label = { _: Long -> "" }
        rule.setContent {
            val times = listOf(start, start + 11 * min, start + 30 * min).associateWith { formatTime(it) }
            label = { times.getValue(it) }
            Box(Modifier.width(800.dp)) {
                GuideHeader(start, 120 * min, 30 * min, 550.dp, "Today", nowMs = start + 11 * min)
            }
        }
        rule.onNodeWithTag("guide_now_time", useUnmergedTree = true).assertTextEquals(label(start + 11 * min))
        fun placed(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }
        assertEquals(0, placed(label(start))) // under the bubble: left out
        assertEquals(1, placed(label(start + 30 * min)))
    }
}

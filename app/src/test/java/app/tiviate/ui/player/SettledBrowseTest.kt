package app.tiviate.ui.player

import app.tiviate.data.Category
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Owner, on his TV: moving through many groups loads only the one the focus rests on, not every group on the way. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettledBrowseTest {

    @Test
    fun onlyTheGroupTheFocusRestsOnLoads() = runTest {
        val loaded = mutableListOf<Category>()
        val browse = SettledBrowse(backgroundScope) { { loaded += it } }
        (1..10).forEach { i ->
            browse.focus(Category.Group("G$i"))
            advanceTimeBy(80) // a held Down: a step every 80 ms
        }
        assertEquals("nothing while moving", emptyList<Category>(), loaded)
        advanceTimeBy(SettledBrowse.SETTLE_MS)
        runCurrent()
        assertEquals(listOf(Category.Group("G10")), loaded)
    }

    @Test
    fun leavingTheGroupsLoadsTheWaitingOneAtOnce() = runTest {
        val loaded = mutableListOf<Category>()
        val browse = SettledBrowse(backgroundScope) { { loaded += it } }
        browse.focus(Category.Group("News"))
        browse.flush() // Right into the channels
        assertEquals(listOf(Category.Group("News")), loaded)
        advanceTimeBy(SettledBrowse.SETTLE_MS * 2)
        runCurrent()
        assertEquals("not twice", listOf(Category.Group("News")), loaded)
    }
}

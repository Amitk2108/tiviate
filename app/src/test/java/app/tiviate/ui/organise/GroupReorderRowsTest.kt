package app.tiviate.ui.organise

import app.tiviate.data.db.GroupRow
import app.tiviate.data.db.LibraryGroup
import org.junit.Assert.assertEquals
import org.junit.Test

/** Reddit (Jack2102, WillingObscurity): hidden groups stay out of Reorder. */
class GroupReorderRowsTest {
    @Test
    fun tvGroupsLeaveOutTheHiddenOnesAndKeepTheirOrder() {
        val groups = listOf(
            GroupRow("A", null, 3, hidden = true, position = 0),
            GroupRow("B", "Bee", 2, hidden = false, position = 1),
            GroupRow("C", null, 1, hidden = true, position = 2),
            GroupRow("D", null, 4, hidden = false, position = 3),
        )
        assertEquals(listOf("B" to "Bee", "D" to "D"), groupReorderRows(groups))
    }

    /** Reddit (dberthia): a filter instead of scrolling through hundreds of groups. */
    @Test
    fun theFilterKeepsGroupsWhoseNameHasTheTextInAnyCase() {
        val names = listOf("UK | Sports", "uk news", "Arabic Movies", "US Sports")
        assertEquals(listOf("UK | Sports", "uk news"), matching(names, " uk ") { it })
        assertEquals(names, matching(names, "") { it })
    }

    @Test
    fun filmGroupsLeaveOutTheHiddenOnesAndNameTheUngroupedOther() {
        val groups = listOf(LibraryGroup("Action", 5, hidden = false), LibraryGroup("Adult", 9, hidden = true), LibraryGroup(null, 2, hidden = false))
        assertEquals(listOf("Action" to "Action", "" to "Other"), libraryReorderRows(groups, other = "Other"))
    }
}

package app.tiviate.ui.guide

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockOnlyTest {
    @Test
    fun dropsAmAndPmWhereverTheyAre() {
        assertEquals("11:49", clockOnly("11:49 PM"))
        assertEquals("11:49", clockOnly("11:49\u202fPM"))
        assertEquals("11:49", clockOnly("오후 11:49"))
        assertEquals("23:49", clockOnly("23:49"))
        assertEquals("9.05", clockOnly("9.05"))
    }

    @Test
    fun leavesWhatItCannotReadAlone() {
        assertEquals("", clockOnly(""))
        assertEquals("noon", clockOnly("noon"))
    }
}

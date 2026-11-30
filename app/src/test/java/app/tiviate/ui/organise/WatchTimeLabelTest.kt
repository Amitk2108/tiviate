package app.tiviate.ui.organise

import org.junit.Assert.assertEquals
import org.junit.Test

class WatchTimeLabelTest {

    @Test
    fun minutesUnderAnHourThenHoursAndMinutes() {
        assertEquals("5 min", watchTimeLabel(5 * 60 + 59))
        assertEquals("59 min", watchTimeLabel(59 * 60))
        assertEquals("1 h", watchTimeLabel(3_600))
        assertEquals("2 h 5 min", watchTimeLabel(2 * 3_600 + 5 * 60))
    }
}

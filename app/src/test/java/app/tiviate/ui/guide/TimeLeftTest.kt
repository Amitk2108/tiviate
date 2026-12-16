package app.tiviate.ui.guide

import org.junit.Assert.assertEquals
import org.junit.Test

/** The guide's on-air line: minutes under an hour, then hours and minutes. */
class TimeLeftTest {
    @Test
    fun underAnHourIsMinutes() = assertEquals("54 min left", timeLeft(54))

    @Test
    fun overAnHourIsHoursAndMinutes() = assertEquals("1 h 34 min left", timeLeft(94))

    @Test
    fun wholeHoursHaveNoMinutes() = assertEquals("2 h left", timeLeft(120))
}

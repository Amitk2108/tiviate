package app.tiviate.data.record

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** "Download season" → Tonight at 2:00: the next 2:00, today's if it's still to come. */
class DownloadTimeTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(day: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun theNextTwoOClockAtNight() {
        val tz = java.util.TimeZone.getTimeZone(zone)
        assertEquals(at(12, 2, 0), Recordings.tonightAt2(at(11, 21, 30), tz))
        assertEquals(at(12, 2, 0), Recordings.tonightAt2(at(12, 1, 15), tz))
        assertEquals(at(13, 2, 0), Recordings.tonightAt2(at(12, 2, 0), tz))
    }
}

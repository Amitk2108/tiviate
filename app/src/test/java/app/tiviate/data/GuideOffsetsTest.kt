package app.tiviate.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** imd-tv idea (0.7.4): Guide time per guide channel, as Settings keeps it. */
class GuideOffsetsTest {
    @Test
    fun setChangedAndDropped() {
        var stored = GuideOffsets.with(emptySet(), "1:bbc1", 60)
        stored = GuideOffsets.with(stored, "1:itv", -30)
        assertEquals(mapOf("1:bbc1" to 60, "1:itv" to -30), GuideOffsets.decode(stored))
        stored = GuideOffsets.with(stored, "1:bbc1", 0)
        assertEquals("0 is as the guide says: nothing kept", mapOf("1:itv" to -30), GuideOffsets.decode(stored))
    }

    /** Reddit (ex58): minutes, not only half hours; the older steps stay so a saved one still shows ticked. */
    @Test
    fun stepsOfferMinutesAndKeepTheOlderOnes() {
        assertTrue(GuideOffsets.STEPS.containsAll(listOf(-60, -45, -30, -15, -10, -5, 0, 5, 10, 15, 30, 45, 60)))
        assertTrue(GuideOffsets.STEPS.containsAll(listOf(-180, -120, -90, 90, 120, 180)))
        assertEquals(GuideOffsets.STEPS.sorted(), GuideOffsets.STEPS)
        assertEquals(GuideOffsets.STEPS.map { -it }.sorted(), GuideOffsets.STEPS)
    }
}

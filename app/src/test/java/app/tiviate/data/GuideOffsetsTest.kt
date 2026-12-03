package app.tiviate.data

import org.junit.Assert.assertEquals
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
}

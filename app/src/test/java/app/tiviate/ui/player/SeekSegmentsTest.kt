package app.tiviate.ui.player

import app.tiviate.data.db.ProgrammeEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class SeekSegmentsTest {
    private fun programme(startMs: Long, stopMs: Long) =
        ProgrammeEntity(sourceId = 1, epgRef = "a", title = "t", description = null, startMs = startMs, stopMs = stopMs, generation = 1)

    @Test
    fun programmesArePlacedOnTheRewindWindowAndCutAtItsEnds() {
        val places = seekSegments(listOf(programme(900, 1_200), programme(0, 100), programme(400, 900)), windowMs = 500, nowMs = 1_000)
        assertEquals(listOf(0f to 0.8f, 0.8f to 1f), places.map { it.from to it.to })
    }

    @Test
    fun anEmptyWindowHasNoPlaces() {
        assertEquals(emptyList<SeekSegment>(), seekSegments(listOf(programme(0, 100)), windowMs = 0, nowMs = 50))
    }
}

package app.tiviate.data.record

import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** Record series: every airing of a show on a channel, or skipping episodes already recorded. */
class SeriesRecordingsTest {
    private val h = 3_600_000L
    private fun prog(start: Long, title: String = "Bluey", episode: String? = null) =
        ProgrammeEntity(sourceId = 1, epgRef = "1:ch", startMs = start, stopMs = start + h / 2, title = title, episode = episode, generation = 0)
    private fun rec(start: Long, title: String, status: String = RecordingStatus.SCHEDULED) =
        RecordingEntity(playlistId = 1, stableKey = "k", channelName = "Kids", title = title, startMs = start, stopMs = start + h, status = status)

    @Test
    fun aRuleIsKeptAndReadBack() {
        val r = SeriesRecordings.Rule(1, "k", "Bluey", skipRepeats = true)
        assertEquals(r, SeriesRecordings.Rule.parse(r.stored))
    }

    @Test
    fun everyComingAiringOfTheShowNotBookedYet() {
        val rule = SeriesRecordings.Rule(1, "k", "bluey", skipRepeats = false)
        val programmes = listOf(prog(-h), prog(h), prog(2 * h, title = "News"), prog(3 * h), prog(5 * h))
        val existing = listOf(rec(3 * h, "Bluey", RecordingStatus.CANCELLED)) // a cancelled airing stays cancelled
        assertEquals(listOf(h, 5 * h), SeriesRecordings.toBook(rule, programmes, existing, now = 0).map { it.startMs })
    }

    @Test
    fun skipRepeatsLeavesOutEpisodesAlreadyRecorded() {
        val rule = SeriesRecordings.Rule(1, "k", "Bluey", skipRepeats = true)
        val programmes = listOf(prog(h, episode = "S1E1"), prog(2 * h, episode = "S1E2"), prog(3 * h, episode = "S1E2"), prog(4 * h))
        val existing = listOf(rec(-10 * h, "Bluey · S1E1", RecordingStatus.DONE))
        assertEquals("S1E1 recorded before, S1E2 once, no episode: recorded", listOf(2 * h, 4 * h), SeriesRecordings.toBook(rule, programmes, existing, now = 0).map { it.startMs })
        assertEquals("Bluey · S1E2", SeriesRecordings.named(programmes[1]))
    }
}

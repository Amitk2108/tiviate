package app.tiviate.data.record

import app.tiviate.core.match.Seen
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Leagues
import app.tiviate.core.sports.Side
import app.tiviate.data.BoardGame
import app.tiviate.data.GameChannel
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Record this game and Record my teams' games: how long, and what gets booked. */
class SportsRecordingsTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private fun side(id: String, name: String) = Side(id, name, name, listOf(name), null, false)
    private fun game(id: String, league: String = "hockey/nhl", start: Long = now + hour, state: GameState = GameState.PRE, end: Long? = null, allDay: Boolean = false) =
        Game(id, league, start, end, allDay, state, null, "Leafs at Canadiens $id", side("10", "Canadiens"), side("21", "Leafs"), emptyList())
    private val tsn = ChannelEntity(
        playlistId = 1, stableKey = "tsn", number = 1, name = "TSN 2", groupName = null, logoUrl = null, streamUrl = "s", tvgId = null,
        tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null, catchupDays = null, sortIndex = 1, syncStamp = 1,
    )
    private fun card(g: Game, followed: Boolean = true, channel: Boolean = true) =
        BoardGame(g, Leagues.byId(g.league)!!, if (channel) listOf(GameChannel(tsn, Seen.MAYBE, null)) else emptyList(), if (followed) setOf("10") else emptySet(), g.startMs)

    @Test
    fun aGameLastsItsSportsUsualLength() {
        assertEquals(now + hour + 2 * hour + 45 * 60_000, SportsRecordings.expectedEndMs(game("1")))
        assertEquals(now + hour + 2 * hour, SportsRecordings.expectedEndMs(game("2", league = "soccer/eng.1")))
        assertEquals("a near end from the feed", now + 2 * hour, SportsRecordings.expectedEndMs(game("3", start = now, end = now + 2 * hour)))
        assertEquals("not a Test's five days", now + 4 * hour, SportsRecordings.expectedEndMs(game("4", league = "cricket/intl", start = now, end = now + 120 * hour)))
        assertFalse("a tournament all week", SportsRecordings.recordable(game("5", allDay = true)))
        assertFalse(SportsRecordings.recordable(game("6", state = GameState.POST)))
    }

    @Test
    fun followedTeamsGamesWithAChannelAreBookedOnce() {
        val booked = RecordingEntity(playlistId = 1, stableKey = "tsn", channelName = "TSN 2", title = "Leafs at Canadiens 2", startMs = now + hour, stopMs = now + 4 * hour, status = RecordingStatus.CANCELLED)
        val due = SportsRecordings.toBook(
            listOf(
                card(game("1")), card(game("2")), card(game("3"), followed = false), card(game("4"), channel = false),
                card(game("5", start = now + 30 * hour)), card(game("6", state = GameState.LIVE, start = now - hour)),
            ),
            listOf(booked), now,
        )
        assertEquals("booked or cancelled before, not followed, no channel, more than a day off: left out", listOf("1", "6"), due.map { it.game.id })
    }
}

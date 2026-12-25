package app.tiviate.data.record

import android.content.Context
import app.tiviate.TiviateApp
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.data.BoardGame
import app.tiviate.data.SportsDay
import app.tiviate.data.db.RecordingEntity
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Sports → hold OK → Record this game, and Settings → Sports → Record my teams' games. */
object SportsRecordings {
    private const val MIN = 60_000L
    private const val HOUR = 3_600_000L

    /** When [g] should be over: a usual length for its sport after the start (the feed's end only for a short one). */
    fun expectedEndMs(g: Game): Long {
        val league = g.league
        val usual = when {
            league.startsWith("soccer/") || league.startsWith("rugby") -> 2 * HOUR
            league.startsWith("football/") -> 3 * HOUR + 30 * MIN
            league.startsWith("basketball/") -> 2 * HOUR + 30 * MIN
            league.startsWith("hockey/") -> 2 * HOUR + 45 * MIN
            league.startsWith("baseball/") -> 3 * HOUR + 15 * MIN
            league.startsWith("cricket/") -> 4 * HOUR
            league.startsWith("racing/") -> 2 * HOUR + 30 * MIN
            league.startsWith("mma/") -> 5 * HOUR
            else -> 3 * HOUR
        }
        // A cricket match "ends" at 23:59 the next day, a Test five days on: the feed's end only when it is near.
        return g.endMs?.takeIf { it > g.startMs && it - g.startMs <= 8 * HOUR } ?: (g.startMs + usual)
    }

    /** A game that can be recorded: a set time, not a week-long tournament, not over. */
    fun recordable(g: Game): Boolean = g.timeValid && !g.allDay && g.state != GameState.POST

    /** Records [g] on its best channel from kick-off (now, once started) to its expected end; that end, or null without a channel. */
    suspend fun record(context: Context, g: BoardGame, now: Long = System.currentTimeMillis()): Long? {
        val channel = g.channels.firstOrNull()?.channel ?: return null
        if (!recordable(g.game)) return null
        val s = (context.applicationContext as TiviateApp).graph.settings.settings.first()
        val stop = expectedEndMs(g.game) + Recordings.lateMs(s)
        if (stop <= now) return null
        Recordings.schedule(context, channel, g.game.title, maxOf(now, g.game.startMs), stop)
        return stop
    }

    /** The followed teams' games of [mine] to book: with a channel, starting within a day, not booked (or cancelled) before. */
    internal fun toBook(mine: List<BoardGame>, existing: List<RecordingEntity>, now: Long): List<BoardGame> = mine.filter { g ->
        g.followed.isNotEmpty() && g.channels.isNotEmpty() && recordable(g.game) && g.game.startMs - now < 24 * HOUR &&
            existing.none { it.title == g.game.title && abs(it.startMs - g.game.startMs) < 6 * HOUR }
    }

    private val booking = Mutex()

    /** "Record my teams' games" (off by default): books what [toBook] finds on today's board. */
    suspend fun bookDue(context: Context, now: Long = System.currentTimeMillis()) = booking.withLock {
        val graph = (context.applicationContext as TiviateApp).graph
        val s = graph.settings.settings.first()
        if (!s.sports.sportsRecordTeams || !s.recordingAllowed || !s.sports.sportsScores || s.sports.sportsTeams.isEmpty()) return@withLock
        val board = graph.scores.board(s.activePlaylistId ?: return@withLock, SportsDay.TODAY) ?: return@withLock
        val existing = graph.db.recordings().observeAll().first()
        for (g in toBook(board.mine, existing, now)) record(context, g, now)
    }
}

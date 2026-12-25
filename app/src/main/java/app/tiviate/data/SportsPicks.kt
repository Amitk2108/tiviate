package app.tiviate.data

import app.tiviate.core.match.EventChannels
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.Leagues
import app.tiviate.data.db.ChannelEntity

/** A channel the viewer picked in Choose a channel: for one game ([gameId]), or for a team's games ([team], "family:teamId"). */
data class SportsPick(val gameId: String?, val team: String?, val playlistId: Long, val stableKey: String, val untilMs: Long)

/**
 * Choose a channel's memory, kept in [AppSettings.sports.sportsPicks]. A game's pick lasts until two days after
 * its start; a team's ("Always use TSN 1 for the Canadiens") until another is picked. A provider's event channel, renamed
 * for each event, is only ever remembered for its game.
 */
object SportsPicks {
    private const val SEP = '\u001F'
    private const val KEEP_MS = 2 * 24 * 3_600_000L

    fun teamKey(league: String, teamId: String) = Leagues.family(league) + ":" + teamId

    fun encode(p: SportsPick): String = listOf(if (p.gameId != null) "g" else "t", p.gameId ?: p.team, p.playlistId, p.stableKey, p.untilMs).joinToString(SEP.toString())

    fun decode(s: String): SportsPick? {
        val f = s.split(SEP)
        if (f.size != 5) return null
        val pid = f[2].toLongOrNull() ?: return null
        val until = f[4].toLongOrNull() ?: return null
        return when (f[0]) {
            "g" -> SportsPick(f[1], null, pid, f[3], until)
            "t" -> SportsPick(null, f[1], pid, f[3], until)
            else -> null
        }
    }

    /** The pick for [game]: its own, else one of its teams'. */
    fun of(stored: Set<String>, game: Game): SportsPick? {
        val all = stored.mapNotNull(::decode)
        all.firstOrNull { it.gameId == game.id }?.let { return it }
        val teams = listOfNotNull(game.home?.id, game.away?.id).map { teamKey(game.league, it) }
        return teams.firstNotNullOfOrNull { t -> all.firstOrNull { it.team == t } }
    }

    /**
     * [stored] with [channel] picked for [game], or for the team [teamId] of it (null: the game only). A team's pick replaces
     * that team's earlier one and the game's own; picks of games two days past are dropped on the way.
     */
    fun remember(stored: Set<String>, game: Game, teamId: String?, channel: ChannelEntity, now: Long): Set<String> {
        val team = teamId?.takeIf { !EventChannels.renamedDaily(channel.name, channel.groupName) }?.let { teamKey(game.league, it) }
        val kept = stored.filter { e ->
            val p = decode(e) ?: return@filter false
            p.gameId != game.id && (team == null || p.team != team) && (p.gameId == null || p.untilMs > now)
        }
        val pick = if (team != null) SportsPick(null, team, channel.playlistId, channel.stableKey, 0)
            else SportsPick(game.id, null, channel.playlistId, channel.stableKey, game.startMs + KEEP_MS)
        return (kept + encode(pick)).toSet()
    }
}

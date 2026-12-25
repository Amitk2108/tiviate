package app.tiviate.core.sports

/**
 * Sports alerts while Tiviate is closed: from one look at the followed teams' games to the next (every 15 minutes), what
 * to tell: a kick-off, goals ([GoalAlerts]) and a final score. The state between looks is a string the caller keeps.
 */
object SportsAlerts {
    enum class Kind { KICKOFF, GOAL, FINAL }

    data class Alert(val game: Game, val kind: Kind)

    private const val SEP = '\u001F'
    private const val KICKOFF_MS = 15 * 60_000L

    /** The alerts due for [games] as of [nowMs] after the looks [state] remembers, and the state to keep for the next look. */
    fun next(state: String, games: List<Game>, nowMs: Long): Pair<List<Alert>, String> {
        val before = state.lineSequence().mapNotNull { line ->
            line.split(SEP).takeIf { it.size == 3 }?.let { (id, told, score) -> id to (told to score) }
        }.toMap()
        val goals = GoalAlerts.scored(before.mapValues { it.value.second }, games).mapTo(HashSet()) { it.id }
        val alerts = ArrayList<Alert>()
        val kept = games.map { g ->
            val was = before[g.id]
            var told = was?.first.orEmpty()
            // About to start or just started, told once; never by a made-up time.
            val starting = g.timeValid && !g.allDay && g.startMs - nowMs <= KICKOFF_MS && nowMs - g.startMs < KICKOFF_MS && g.state != GameState.POST
            if (starting && 'k' !in told) { alerts += Alert(g, Kind.KICKOFF); told += "k" }
            if (g.id in goals) alerts += Alert(g, Kind.GOAL)
            // A result only for a game seen before it ended: the first look doesn't tell yesterday's.
            if (g.state == GameState.POST && 'f' !in told) { if (was != null) alerts += Alert(g, Kind.FINAL); told += "f" }
            listOf(g.id, told, GoalAlerts.lines(listOf(g)).getValue(g.id)).joinToString(SEP.toString())
        }
        return alerts to kept.joinToString("\n")
    }
}

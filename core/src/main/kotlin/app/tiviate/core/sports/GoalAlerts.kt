package app.tiviate.core.sports

/**
 * Goal alerts for followed teams: a live football (soccer) or hockey game whose score went up since the
 * last look. Basketball and the like score all the time, so they aren't told; a goal taken back isn't a goal.
 */
object GoalAlerts {

    fun goalSport(league: String) = league.startsWith("soccer/") || league.startsWith("hockey/")

    /** Each game's score as last seen, by id ("2-1"). */
    fun lines(games: List<Game>): Map<String, String> = games.associate { it.id to line(it) }

    /** The live goal-sport games of [now] that scored since [before]; a game not seen before only sets its score. */
    fun scored(before: Map<String, String>, now: List<Game>): List<Game> = now.filter { g ->
        val was = before[g.id] ?: return@filter false
        g.state == GameState.LIVE && goalSport(g.league) && total(line(g)) > total(was)
    }

    /** "Arsenal 2–1 Chelsea (67')". */
    fun text(g: Game): String =
        "${g.home?.name.orEmpty()} ${g.home?.score.orEmpty()}–${g.away?.score.orEmpty()} ${g.away?.name.orEmpty()}" + (g.status?.let { " ($it)" } ?: "")

    private fun line(g: Game) = "${g.home?.score.orEmpty()}-${g.away?.score.orEmpty()}"

    private fun total(line: String) = line.split('-').sumOf { it.trim().toIntOrNull() ?: 0 }
}

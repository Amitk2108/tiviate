package app.tiviate.core.sports

import org.junit.Assert.assertEquals
import org.junit.Test

/** Goal alerts for followed teams: a live football or hockey game whose score went up. */
class GoalAlertsTest {
    private fun game(id: String, league: String, home: String, away: String, state: GameState = GameState.LIVE, status: String = "67'") = Game(
        id = id, league = league, startMs = 0, endMs = null, allDay = false, state = state, status = status, title = "",
        home = Side("1", "Arsenal", "ARS", listOf("Arsenal"), home, false), away = Side("2", "Chelsea", "CHE", listOf("Chelsea"), away, false),
        networks = emptyList(),
    )

    @Test
    fun aGoalIsTheScoreGoingUpInALiveFootballOrHockeyGame() {
        val before = GoalAlerts.lines(listOf(game("a", "soccer/eng.1", "1", "1"), game("b", "hockey/nhl", "2", "0"), game("c", "basketball/nba", "80", "78")))
        val now = listOf(game("a", "soccer/eng.1", "2", "1"), game("b", "hockey/nhl", "2", "0"), game("c", "basketball/nba", "82", "78"), game("d", "soccer/esp.1", "1", "0"))
        assertEquals("only the football goal: hockey unchanged, basketball left out, a game not seen before only sets its score", listOf("a"), GoalAlerts.scored(before, now).map { it.id })
        assertEquals("Arsenal 2–1 Chelsea (67')", GoalAlerts.text(now.first()))
        // A goal taken back (VAR) isn't a goal.
        assertEquals(emptyList<String>(), GoalAlerts.scored(GoalAlerts.lines(now), listOf(game("a", "soccer/eng.1", "1", "1"))).map { it.id })
    }
}

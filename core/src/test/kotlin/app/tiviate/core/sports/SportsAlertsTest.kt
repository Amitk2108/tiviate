package app.tiviate.core.sports

import app.tiviate.core.sports.SportsAlerts.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sports alerts while Tiviate is closed: each kick-off, goal and result told once. */
class SportsAlertsTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private fun side(name: String, score: String?) = Side(name, name, name, listOf(name), score, false)
    private fun game(state: GameState, start: Long, home: String? = null, away: String? = null, league: String = "hockey/nhl", id: String = "1") =
        Game(id, league, start, null, false, state, null, "Leafs at Canadiens", side("Canadiens", home), side("Leafs", away), emptyList())

    @Test
    fun aGameIsToldAtKickOffForEachGoalAndAtTheEnd() {
        var state = ""
        fun look(g: Game, at: Long): List<Kind> = SportsAlerts.next(state, listOf(g), at).let { (alerts, next) -> state = next; alerts.map { it.kind } }
        assertEquals("an hour before: nothing", emptyList<Kind>(), look(game(GameState.PRE, now + 60 * min), now))
        assertEquals(listOf(Kind.KICKOFF), look(game(GameState.PRE, now + 60 * min), now + 50 * min))
        assertEquals("not twice", emptyList<Kind>(), look(game(GameState.LIVE, now + 60 * min, "0", "0"), now + 65 * min))
        assertEquals(listOf(Kind.GOAL), look(game(GameState.LIVE, now + 60 * min, "1", "0"), now + 80 * min))
        assertEquals(emptyList<Kind>(), look(game(GameState.LIVE, now + 60 * min, "1", "0"), now + 95 * min))
        assertEquals(listOf(Kind.FINAL), look(game(GameState.POST, now + 60 * min, "1", "0"), now + 200 * min))
        assertEquals("once", emptyList<Kind>(), look(game(GameState.POST, now + 60 * min, "1", "0"), now + 215 * min))
    }

    @Test
    fun theFirstLookDoesNotTellYesterdaysResultOrPastGoals() {
        val (first, state) = SportsAlerts.next("", listOf(game(GameState.POST, now - 20 * 60 * min, "3", "2", id = "a"), game(GameState.LIVE, now - 60 * min, "2", "1", id = "b")), now)
        assertEquals(emptyList<SportsAlerts.Alert>(), first)
        val (second, _) = SportsAlerts.next(state, listOf(game(GameState.POST, now - 20 * 60 * min, "3", "2", id = "a"), game(GameState.LIVE, now - 60 * min, "2", "1", id = "b")), now + 15 * min)
        assertEquals("nor the next one", emptyList<SportsAlerts.Alert>(), second)
    }

    @Test
    fun basketballPointsAreNotGoalsAndBrokenStateIsIgnored() {
        val (alerts, _) = SportsAlerts.next("junk\n1\u001Fk\u001F50-48", listOf(game(GameState.LIVE, now - 60 * min, "52", "48", league = "basketball/nba")), now)
        assertEquals(emptyList<SportsAlerts.Alert>(), alerts)
    }
}

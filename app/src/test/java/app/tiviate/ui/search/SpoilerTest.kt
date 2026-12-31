package app.tiviate.ui.search

import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Leagues
import app.tiviate.core.sports.Side
import app.tiviate.data.BoardGame
import app.tiviate.data.ScoreSpoilers
import app.tiviate.data.SportsBoard
import org.junit.Assert.assertEquals
import org.junit.Test

/** Tevium idea (0.7.4): spoiler-free scores, hidden until the viewer asks. */
class SpoilerTest {
    private fun card(id: String, state: GameState, followed: Set<String> = emptySet()) = BoardGame(
        Game(id, "soccer/eng.1", 0L, null, false, state, null, "A v B", side("1", "A"), side("2", "B"), emptyList()),
        Leagues.byId("soccer/eng.1")!!, emptyList(), followed, 0L,
    )
    private fun side(id: String, name: String) = Side(id, name, name, listOf(name), "2", false)

    @Test
    fun scoresHideAsChosenUntilAGameIsRevealed() {
        val live = card("1", GameState.LIVE)
        val mineDone = card("2", GameState.POST, followed = setOf("1"))
        val later = card("3", GameState.PRE)
        val all = listOf(live, mineDone, later)
        fun hidden(mode: ScoreSpoilers, revealed: Set<String> = emptySet()) = all.filter { scoreHidden(it, mode, revealed) }.map { it.game.id }

        assertEquals(emptyList<String>(), hidden(ScoreSpoilers.OFF))
        assertEquals("a game not started has no score to hide", listOf("1", "2"), hidden(ScoreSpoilers.ALL))
        assertEquals(listOf("2"), hidden(ScoreSpoilers.FOLLOWED))
        assertEquals(listOf("1"), hidden(ScoreSpoilers.ALL, revealed = setOf("2")))
    }

    /** Reports 646 to 709: Brisbane is in the men's and the women's tennis with one id; twice in the list closed the app. */
    @Test
    fun aTournamentInTwoLeaguesIsInTheListOnce() {
        val brisbane = card("970-2027", GameState.LIVE)
        val other = card("1", GameState.PRE)
        val board = SportsBoard(emptyList(), listOf(Leagues.byId("tennis/atp")!! to listOf(brisbane, other), Leagues.byId("tennis/wta")!! to listOf(brisbane)), failed = false, seenProgrammes = emptySet())
        assertEquals(listOf("970-2027", "1"), boardGames(board, null).map { it.game.id })
        assertEquals("each tour still has it", listOf("970-2027"), boardGames(board, "tennis/wta").map { it.game.id })
    }

    /** Discussion #184 (drnks1-rgb): with every score hidden the results go, and a league with nothing else goes with them. */
    @Test
    fun theBoardWithoutResultsKeepsGamesOnNowAndToCome() {
        val live = card("1", GameState.LIVE)
        val done = card("2", GameState.POST)
        val later = card("3", GameState.PRE)
        val league = live.league
        val board = withoutResults(SportsBoard(listOf(done, later), listOf(league to listOf(live, done), league to listOf(done)), failed = false, seenProgrammes = emptySet()))
        assertEquals(listOf(later), board.mine)
        assertEquals(listOf(league to listOf(live)), board.leagues)
    }
}

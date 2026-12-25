package app.tiviate.data

import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Side
import app.tiviate.core.sports.SportsAlerts
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sports alerts when Tiviate is closed: with Hide scores on, a notification says no score. */
class SportsAlertTextTest {
    private val game = Game(
        "1", "soccer/eng.1", 0L, null, false, GameState.POST, "FT", "Chelsea at Arsenal",
        Side("359", "Arsenal", "Arsenal", listOf("Arsenal"), "2", true), Side("363", "Chelsea", "Chelsea", listOf("Chelsea"), "1", false), emptyList(),
    )

    @Test
    fun scoresShowOnlyWhenNotHidden() {
        assertEquals("Final: Arsenal 2–1 Chelsea", SportsAlertWorker.text(SportsAlerts.Alert(game, SportsAlerts.Kind.FINAL), hideScores = false))
        assertEquals("Final score: hidden", SportsAlertWorker.text(SportsAlerts.Alert(game, SportsAlerts.Kind.FINAL), hideScores = true))
        assertEquals("Goal: Arsenal 2–1 Chelsea (FT)", SportsAlertWorker.text(SportsAlerts.Alert(game, SportsAlerts.Kind.GOAL), hideScores = false))
        assertEquals("Goal", SportsAlertWorker.text(SportsAlerts.Alert(game, SportsAlerts.Kind.GOAL), hideScores = true))
        assertEquals("Starting now", SportsAlertWorker.text(SportsAlerts.Alert(game, SportsAlerts.Kind.KICKOFF), hideScores = true))
    }
}

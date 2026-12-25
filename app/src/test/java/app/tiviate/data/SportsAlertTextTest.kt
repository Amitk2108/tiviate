package app.tiviate.data

import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Side
import app.tiviate.core.sports.SportsAlerts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sports alerts when Tiviate is closed: with Hide scores on, a notification says no score; a kick-off reads as a reminder. */
class SportsAlertTextTest {
    private val game = Game(
        "1", "soccer/eng.1", 0L, null, false, GameState.POST, "FT", "Chelsea at Arsenal",
        Side("359", "Arsenal", "Arsenal", listOf("Arsenal"), "2", true), Side("363", "Chelsea", "Chelsea", listOf("Chelsea"), "1", false), emptyList(),
    )

    private fun text(kind: SportsAlerts.Kind, hideScores: Boolean, now: Long = 0L) =
        SportsAlertWorker.text(SportsAlerts.Alert(game, kind), hideScores, now) { "20:00" }

    @Test
    fun scoresShowOnlyWhenNotHidden() {
        assertEquals("Final: Arsenal 2–1 Chelsea", text(SportsAlerts.Kind.FINAL, hideScores = false))
        assertEquals("Final score: hidden", text(SportsAlerts.Kind.FINAL, hideScores = true))
        assertEquals("Goal: Arsenal 2–1 Chelsea (FT)", text(SportsAlerts.Kind.GOAL, hideScores = false))
        assertEquals("Goal", text(SportsAlerts.Kind.GOAL, hideScores = true))
    }

    @Test
    fun aKickOffSaysItsTimeBeforeItStarts() {
        assertEquals("Starts at 20:00", text(SportsAlerts.Kind.KICKOFF, hideScores = true, now = -10 * 60_000L))
        assertEquals("Starting now", text(SportsAlerts.Kind.KICKOFF, hideScores = true, now = 60_000L))
    }

    @Test
    fun theLookRunsOnlyWithTheSettingScoresAndATeam() {
        val on = AppSettings(sports = SportsPrefs(sportsAlertsClosed = true, sportsScores = true, sportsTeams = setOf("soccer/eng.1\u001F359\u001FArsenal")))
        assertTrue(SportsAlertWorker.wanted(on))
        assertFalse(SportsAlertWorker.wanted(on.copy(sports = on.sports.copy(sportsAlertsClosed = false))))
        assertFalse("scores off stops it", SportsAlertWorker.wanted(on.copy(sports = on.sports.copy(sportsScores = false))))
        assertFalse("no team followed", SportsAlertWorker.wanted(on.copy(sports = on.sports.copy(sportsTeams = emptySet()))))
    }
}

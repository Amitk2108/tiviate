package app.tiviate.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** imd-tv idea (0.7.4): a game's page from ESPN's public summary: key moments, line-ups, form and the league table. */
@RunWith(AndroidJUnit4::class)
class GameDetailsTest {
    private val summary = """{
      "keyEvents":[
        {"type":{"text":"Kickoff"},"clock":{"displayValue":""},"text":""},
        {"type":{"text":"Goal"},"clock":{"displayValue":"5'"},"text":"Goal! Everton 0, Liverpool 1. Dominik Szoboszlai (Liverpool)"},
        {"type":{"text":"Yellow Card"},"clock":{"displayValue":"31'"},"text":"Michael Keane (Everton) is shown the yellow card."},
        {"type":{"text":"Halftime"},"clock":{"displayValue":"45'+2'"},"text":"First Half ends, Everton 1, Liverpool 1."}
      ],
      "rosters":[
        {"team":{"displayName":"Everton"},"roster":[{"starter":true,"athlete":{"displayName":"Jordan Pickford"}},{"starter":false,"athlete":{"displayName":"Sub One"}}]},
        {"team":{"displayName":"Liverpool"},"roster":[{"starter":true,"athlete":{"displayName":"Alisson Becker"}}]}
      ],
      "lastFiveGames":[{"team":{"displayName":"Everton"},"events":[{"gameResult":"W"},{"gameResult":"D"},{"gameResult":"L"}]}],
      "standings":{"groups":[{"standings":{"entries":[
        {"team":"Arsenal","stats":[{"name":"gamesPlayed","displayValue":"13"},{"name":"points","displayValue":"30"}]},
        {"team":"Liverpool","stats":[{"name":"gamesPlayed","displayValue":"13"},{"name":"points","displayValue":"25"}]}
      ]}}]}
    }"""

    @Test
    fun aSummaryGivesMomentsLineUpsFormAndTable() {
        val d = GameDetails.parse(summary)
        assertEquals("goals and cards, not kick-off or half-time", listOf("5'" to "Goal", "31'" to "Yellow Card"), d.moments.map { it.clock to it.kind })
        assertEquals(listOf("Everton" to listOf("Jordan Pickford"), "Liverpool" to listOf("Alisson Becker")), d.lineUps)
        assertEquals(listOf("Everton" to "W D L"), d.form)
        assertEquals(listOf(GameDetails.TableRow(1, "Arsenal", 13, 30), GameDetails.TableRow(2, "Liverpool", 13, 25)), d.table)
    }

    @Test
    fun aSummaryWithNothingUsefulIsEmpty() {
        val d = GameDetails.parse("""{"header":{}}""")
        assertTrue(d.isEmpty)
        assertTrue("nonsense is empty too, not a crash", GameDetails.parse("not json").isEmpty)
    }

    /** Live stats: the score by period, a US sport's scoring plays, team stats side by side and injuries. */
    @Test
    fun aHockeySummaryGivesItsBoxScoreScoringStatsAndInjuries() {
        val d = GameDetails.parse("""{
          "header":{"competitions":[{"competitors":[
            {"team":{"displayName":"Columbus Blue Jackets"},"score":"4","linescores":[{"displayValue":"0"},{"displayValue":"3"},{"displayValue":"0"},{"displayValue":"1"}]},
            {"team":{"displayName":"Montreal Canadiens"},"score":"3","linescores":[{"displayValue":"1"},{"displayValue":"1"},{"displayValue":"1"},{"displayValue":"0"}]}]}]},
          "plays":[
            {"type":{"text":"Faceoff"},"text":"Faceoff won","scoringPlay":false},
            {"type":{"text":"Goal"},"text":"Cole Caufield Goal (12) Wrist Shot","period":{"displayValue":"1st"},"clock":{"displayValue":"19:35"},"scoringPlay":true}],
          "boxscore":{"teams":[
            {"team":{"displayName":"Montreal Canadiens"},"statistics":[{"label":"Shots","displayValue":"20"},{"label":"Hits","displayValue":"16"}]},
            {"team":{"displayName":"Columbus Blue Jackets"},"statistics":[{"label":"Shots","displayValue":"28"},{"label":"Hits","displayValue":"13"}]}]},
          "injuries":[{"team":{"displayName":"Columbus Blue Jackets"},"injuries":[{"status":"Day-To-Day","athlete":{"displayName":"Adam Fantilli"}}]}]
        }""")
        assertEquals(
            listOf(GameDetails.LineScore("Columbus Blue Jackets", listOf("0", "3", "0", "1"), "4"), GameDetails.LineScore("Montreal Canadiens", listOf("1", "1", "1", "0"), "3")),
            d.lineScore,
        )
        assertEquals(listOf(GameDetails.Moment("1st 19:35", "Goal", "Cole Caufield Goal (12) Wrist Shot")), d.moments)
        assertEquals("Montreal Canadiens" to "Columbus Blue Jackets", d.statTeams)
        assertEquals(listOf(Triple("Shots", "20", "28"), Triple("Hits", "16", "13")), d.stats)
        assertEquals(listOf("Columbus Blue Jackets" to listOf("Adam Fantilli (Day-To-Day)")), d.injuries)
    }
}

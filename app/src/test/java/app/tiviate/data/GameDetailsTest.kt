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
}

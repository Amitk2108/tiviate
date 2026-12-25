package app.tiviate.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Sports → Standings from ESPN's public standings, trimmed to what Tiviate reads. */
@RunWith(AndroidJUnit4::class)
class StandingsTest {
    private fun stat(name: String, display: String, value: Double? = display.trimStart('+').toDoubleOrNull(), abbreviation: String? = null) =
        """{"name":"$name","displayValue":"$display"${value?.let { ",\"value\":$it" } ?: ""}${abbreviation?.let { ",\"abbreviation\":\"$it\"" } ?: ""}}"""

    private fun team(id: String, name: String, short: String) =
        """{"id":"$id","displayName":"$name","shortDisplayName":"$short","logos":[{"href":"https://a.espncdn.com/$id.png"},{"href":"https://a.espncdn.com/$id-dark.png"}]}"""

    @Test
    fun aFootballTableHasDrawsGoalDifferenceAndZones() {
        val json = """{"name":"Premier League","children":[{"name":"2026-27 English Premier League","standings":{"entries":[
          {"team":${team("382", "Manchester City", "Man City")},"note":{"color":"##B5E7CE","description":"Europa League"},
           "stats":[${stat("rank", "2")},${stat("gamesPlayed", "16")},${stat("wins", "10")},${stat("ties", "4", abbreviation = "D")},${stat("losses", "2")},${stat("pointDifferential", "+9")},${stat("points", "34")}]},
          {"team":${team("359", "Arsenal", "Arsenal")},"note":{"color":"#81D6AC","description":"Champions League"},
           "stats":[${stat("rank", "1")},${stat("gamesPlayed", "16")},${stat("wins", "11")},${stat("ties", "4", abbreviation = "D")},${stat("losses", "1")},${stat("pointDifferential", "+14")},${stat("points", "37")}]}
        ]}}]}"""
        val table = Standings.parse(json)
        val group = table.groups.single()
        assertEquals("2026-27 English Premier League", group.name)
        assertEquals("D", group.draws)
        val (first, second) = group.rows
        assertEquals("by rank, not as listed", "Arsenal", first.name)
        assertEquals(1, first.position)
        assertEquals("https://a.espncdn.com/359.png", first.logo)
        assertEquals(listOf("16", "11", "4", "1", "+14", "37"), listOf(first.played, first.wins, first.draws, first.losses, first.diff, first.points))
        assertEquals("Champions League", first.zone)
        assertEquals(0x81D6AC, first.zoneColor)
        assertEquals("a colour written with two #", 0xB5E7CE, second.zoneColor)
        assertNull("football has no streak", first.streak)
        assertEquals(group to 1, table.find("382"))
    }

    @Test
    fun aHockeyTableHasConferencesOvertimeLossesStreakAndLastTen() {
        fun entry(id: String, name: String, seed: Int, points: Int) = """{"team":${team(id, name, name)},"stats":[
            ${stat("playoffSeed", "$seed")},${stat("gamesPlayed", "36")},${stat("wins", "20")},${stat("losses", "10")},${stat("otLosses", "6", abbreviation = "OTL")},
            ${stat("points", "$points")},${stat("differential", "+1.2")},${stat("pointDifferential", "+20")},${stat("streak", "W3", value = 3.0)},${stat("Last Ten Games", "7-3-0, 0 PTS", value = null)}]}"""
        val json = """{"name":"National Hockey League","children":[
          {"name":"Eastern Conference","standings":{"entries":[${entry("10", "Montreal Canadiens", 4, 44)},${entry("7", "Carolina Hurricanes", 1, 57)}]}},
          {"name":"Western Conference","standings":{"entries":[${entry("25", "Anaheim Ducks", 2, 50)}]}}
        ]}"""
        val table = Standings.parse(json)
        assertEquals(listOf("Eastern Conference", "Western Conference"), table.groups.map { it.name })
        val east = table.groups.first()
        assertEquals("OTL", east.draws)
        assertEquals("by playoff seed", listOf("Carolina Hurricanes", "Montreal Canadiens"), east.rows.map { it.name })
        val habs = east.rows[1]
        assertEquals(listOf("6", "+20", "W3", "7-3-0"), listOf(habs.draws, habs.diff, habs.streak, habs.lastTen))
        assertNull(habs.zone)
    }

    @Test
    fun aBrokenAnswerIsNoTable() {
        assertEquals(Standings(emptyList()), Standings.parse("{\"children\":["))
        assertEquals(Standings(emptyList()), Standings.parse("{}"))
    }
}

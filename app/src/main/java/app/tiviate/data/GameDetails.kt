package app.tiviate.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * A game's page (Sports → hold OK → Game details, an imd-tv idea, 0.7.4), from ESPN's public summary: its moments
 * (goals, cards, or the scoring plays of US sports), the score by period, team stats, the line-ups (starters), injuries,
 * each side's recent form and the league table. What ESPN doesn't give for a sport is simply left out.
 */
data class GameDetails(
    val moments: List<Moment> = emptyList(),
    /** Team to its starters. */
    val lineUps: List<Pair<String, List<String>>> = emptyList(),
    /** Team to its last results, newest last ("W D L"). */
    val form: List<Pair<String, String>> = emptyList(),
    val table: List<TableRow> = emptyList(),
    /** Each side's score by period (quarter, half, inning) and its total. */
    val lineScore: List<LineScore> = emptyList(),
    /** Team stats side by side: the stat, then the two sides' values in [statTeams] order. */
    val stats: List<Triple<String, String, String>> = emptyList(),
    val statTeams: Pair<String, String>? = null,
    /** Team to its injured players, as "Adam Fantilli (Day-To-Day)". */
    val injuries: List<Pair<String, List<String>>> = emptyList(),
) {
    data class Moment(val clock: String, val kind: String, val text: String)
    data class TableRow(val position: Int, val team: String, val played: Int, val points: Int)
    data class LineScore(val team: String, val periods: List<String>, val total: String?)

    val isEmpty: Boolean get() = moments.isEmpty() && lineUps.isEmpty() && form.isEmpty() && table.isEmpty() && lineScore.isEmpty() && stats.isEmpty() && injuries.isEmpty()

    companion object {
        /** Kick-off, half-time and the like say nothing a viewer needs. */
        private val PERIODS = setOf("kickoff", "halftime", "end regular time", "start 2nd half", "end of game", "full time")

        fun parse(json: String): GameDetails = runCatching {
            val root = JSONObject(json)
            val keyEvents = root.optJSONArray("keyEvents").objects().mapNotNull { e ->
                val kind = e.optJSONObject("type")?.optString("text").orEmpty()
                val text = e.optString("text")
                if (kind.isEmpty() || kind.lowercase() in PERIODS || text.isEmpty()) null
                else Moment(e.optJSONObject("clock")?.optString("displayValue").orEmpty(), kind, text)
            }
            // US sports: the scoring plays ("scoringPlays"; the NHL marks them among all its "plays").
            val scoring = (root.optJSONArray("scoringPlays").objects().ifEmpty { root.optJSONArray("plays").objects().filter { it.optBoolean("scoringPlay") } }).mapNotNull { p ->
                val text = p.optString("text").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val clock = listOf(p.optJSONObject("period")?.optString("displayValue").orEmpty(), p.optJSONObject("clock")?.optString("displayValue").orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")
                Moment(clock, p.optJSONObject("type")?.optString("text").orEmpty(), text)
            }
            val sides = root.optJSONObject("header")?.optJSONArray("competitions").objects().firstOrNull()?.optJSONArray("competitors").objects()
            val statTeams = root.optJSONObject("boxscore")?.optJSONArray("teams").objects().mapNotNull { t ->
                val team = t.optJSONObject("team")?.optString("displayName")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                team to t.optJSONArray("statistics").objects().mapNotNull { st ->
                    val label = st.optString("label").ifEmpty { st.optString("name") }
                    st.optString("displayValue").takeIf { label.isNotEmpty() && it.isNotEmpty() }?.let { label to it }
                }
            }.takeIf { it.size == 2 }
            GameDetails(
                moments = keyEvents.ifEmpty { scoring },
                lineUps = root.optJSONArray("rosters").objects().mapNotNull { r ->
                    val team = r.optJSONObject("team")?.optString("displayName").orEmpty()
                    val starters = r.optJSONArray("roster").objects().filter { it.optBoolean("starter") }
                        .mapNotNull { it.optJSONObject("athlete")?.optString("displayName")?.takeIf(String::isNotEmpty) }
                    if (team.isEmpty() || starters.isEmpty()) null else team to starters
                },
                form = root.optJSONArray("lastFiveGames").objects().mapNotNull { f ->
                    val team = f.optJSONObject("team")?.optString("displayName").orEmpty()
                    val results = f.optJSONArray("events").objects().mapNotNull { it.optString("gameResult").takeIf(String::isNotEmpty) }
                    if (team.isEmpty() || results.isEmpty()) null else team to results.joinToString(" ")
                },
                table = root.optJSONObject("standings")?.optJSONArray("groups").objects().firstOrNull()
                    ?.optJSONObject("standings")?.optJSONArray("entries").objects().mapIndexedNotNull { i, e ->
                        val team = e.optString("team").takeIf(String::isNotEmpty) ?: return@mapIndexedNotNull null
                        val stats = e.optJSONArray("stats").objects().associate { it.optString("name") to it.optString("displayValue") }
                        TableRow(i + 1, team, stats["gamesPlayed"]?.toIntOrNull() ?: 0, stats["points"]?.toIntOrNull() ?: 0)
                    },
                lineScore = sides.mapNotNull { c ->
                    val team = c.optJSONObject("team")?.optString("displayName")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val periods = c.optJSONArray("linescores").objects().map { it.optString("displayValue").ifEmpty { it.optString("value") } }
                    if (periods.isEmpty()) null else LineScore(team, periods, c.optString("score").takeIf { it.isNotEmpty() })
                },
                stats = statTeams?.let { (a, b) ->
                    val other = b.second.toMap()
                    a.second.mapNotNull { (label, value) -> other[label]?.let { Triple(label, value, it) } }
                }.orEmpty(),
                statTeams = statTeams?.let { it[0].first to it[1].first },
                injuries = root.optJSONArray("injuries").objects().mapNotNull { i ->
                    val team = i.optJSONObject("team")?.optString("displayName")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val players = i.optJSONArray("injuries").objects().mapNotNull { p ->
                        val name = p.optJSONObject("athlete")?.optString("displayName")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        p.optString("status").takeIf { it.isNotEmpty() }?.let { "$name ($it)" } ?: name
                    }
                    if (players.isEmpty()) null else team to players
                },
            )
        }.getOrDefault(GameDetails())

        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    }
}

package app.tiviate.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * A game's page (Sports → hold OK → Game details, an imd-tv idea, 0.7.4), from ESPN's public summary: its moments
 * (goals, cards), the line-ups (starters), each side's recent form and the league table. What ESPN doesn't give for
 * a sport is simply left out.
 */
data class GameDetails(
    val moments: List<Moment> = emptyList(),
    /** Team to its starters. */
    val lineUps: List<Pair<String, List<String>>> = emptyList(),
    /** Team to its last results, newest last ("W D L"). */
    val form: List<Pair<String, String>> = emptyList(),
    val table: List<TableRow> = emptyList(),
) {
    data class Moment(val clock: String, val kind: String, val text: String)
    data class TableRow(val position: Int, val team: String, val played: Int, val points: Int)

    val isEmpty: Boolean get() = moments.isEmpty() && lineUps.isEmpty() && form.isEmpty() && table.isEmpty()

    companion object {
        /** Kick-off, half-time and the like say nothing a viewer needs. */
        private val PERIODS = setOf("kickoff", "halftime", "end regular time", "start 2nd half", "end of game", "full time")

        fun parse(json: String): GameDetails = runCatching {
            val root = JSONObject(json)
            GameDetails(
                moments = root.optJSONArray("keyEvents").objects().mapNotNull { e ->
                    val kind = e.optJSONObject("type")?.optString("text").orEmpty()
                    val text = e.optString("text")
                    if (kind.isEmpty() || kind.lowercase() in PERIODS || text.isEmpty()) null
                    else Moment(e.optJSONObject("clock")?.optString("displayValue").orEmpty(), kind, text)
                },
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
            )
        }.getOrDefault(GameDetails())

        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    }
}

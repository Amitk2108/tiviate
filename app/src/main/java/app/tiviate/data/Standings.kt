package app.tiviate.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * A league's table from ESPN's public standings: one group per conference or division where ESPN splits it, else one.
 * Columns ESPN doesn't give for a sport (draws, streak, last 10) are null.
 */
data class Standings(val groups: List<Group>) {
    /** [draws] names the third column: "D" (football draws), "T" (ties) or "OTL" (hockey's overtime losses). */
    data class Group(val name: String, val draws: String?, val rows: List<Row>)

    data class Row(
        val position: Int, val teamId: String, val name: String, val short: String, val logo: String?,
        val played: String?, val wins: String?, val draws: String?, val losses: String?, val points: String?, val diff: String?,
        val streak: String?, val lastTen: String?,
        /** A qualification or relegation zone ("Champions League") and its colour (0xRRGGBB). */
        val zone: String?, val zoneColor: Int?,
    )

    /** The group [teamId] is in, with its row's index there. */
    fun find(teamId: String): Pair<Group, Int>? =
        groups.firstNotNullOfOrNull { g -> g.rows.indexOfFirst { it.teamId == teamId }.takeIf { it >= 0 }?.let { g to it } }

    companion object {
        fun parse(json: String): Standings = runCatching { Standings(groups(JSONObject(json))) }.getOrDefault(Standings(emptyList()))

        private fun groups(node: JSONObject): List<Group> {
            val entries = node.optJSONObject("standings")?.optJSONArray("entries").objects()
            val own = if (entries.isEmpty()) emptyList() else listOf(group(node.optString("name"), entries))
            return own + node.optJSONArray("children").objects().flatMap(::groups)
        }

        private fun group(name: String, entries: List<JSONObject>): Group {
            class Read(val e: JSONObject, val stats: Map<String, JSONObject>)
            val read = entries.map { e -> Read(e, e.optJSONArray("stats").objects().associateBy { it.optString("name") }) }
            fun Read.value(name: String): String? = stats[name]?.optString("displayValue")?.takeIf { it.isNotEmpty() }
            fun Read.number(name: String): Double? = stats[name]?.optDouble("value")?.takeIf { !it.isNaN() }
            // ESPN lists some tables (the NHL's) by name: its rank, else the playoff seed, else the points, put them in order.
            val sorted = read.withIndex().sortedWith(
                compareBy<IndexedValue<Read>>({ it.value.number("rank") ?: it.value.number("playoffSeed") ?: Double.MAX_VALUE }, { -(it.value.number("points") ?: 0.0) }, { it.index }),
            ).map { it.value }
            val drawsName = listOf("ties", "otLosses").firstOrNull { n -> read.any { it.stats[n] != null } }
            val drawsLabel = when (drawsName) {
                "otLosses" -> "OTL"
                "ties" -> if (read.any { it.stats["ties"]?.optString("abbreviation") == "D" }) "D" else "T"
                else -> null
            }
            val rows = sorted.mapIndexedNotNull { i, r ->
                val team = r.e.optJSONObject("team") ?: return@mapIndexedNotNull null
                val id = team.optString("id").takeIf { it.isNotEmpty() } ?: return@mapIndexedNotNull null
                val name = team.optString("displayName").ifEmpty { team.optString("name") }
                val note = r.e.optJSONObject("note")
                Row(
                    position = i + 1, teamId = id, name = name, short = team.optString("shortDisplayName").ifEmpty { team.optString("abbreviation").ifEmpty { name } },
                    logo = team.optJSONArray("logos").objects().firstOrNull()?.optString("href")?.takeIf { it.startsWith("https://") },
                    played = r.value("gamesPlayed"), wins = r.value("wins"), draws = drawsName?.let { r.value(it) }, losses = r.value("losses"),
                    points = r.value("points"), diff = r.value("pointDifferential") ?: r.value("differential"),
                    streak = r.value("streak"), lastTen = r.value("Last Ten Games")?.substringBefore(',')?.trim(),
                    zone = note?.optString("description")?.takeIf { it.isNotEmpty() },
                    zoneColor = note?.optString("color")?.trimStart('#')?.toIntOrNull(16),
                )
            }
            return Group(name, drawsLabel, rows)
        }

        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    }
}

package app.tiviate.data

import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * Organise from your phone (Settings → Playlists, 0.7.4; a Tevium idea): what the phone's page asks of the TV,
 * answered as JSON for the playlist [playlistId]. Groups: list, hide, rename, move; a group's channels: list
 * (hidden ones too), hide, rename, favourite; and a backup to the phone or back from it (TV to TV).
 * Only reached with the TV's code ([PhoneLink]).
 */
class PhoneOrganiser(
    private val channels: ChannelRepository,
    private val playlistId: Long,
    private val backup: suspend () -> String,
    private val restore: suspend (String) -> Unit,
    /** A guide (XMLTV) link typed on the phone (an imd-tv idea). */
    private val addGuide: suspend (String) -> Unit = {},
) {
    suspend fun answer(f: Map<String, String>): String = when (f["action"]) {
        "groups" -> JSONObject().put("groups", JSONArray().apply {
            channels.allGroups(playlistId).first().forEach { g ->
                put(JSONObject().put("name", g.name).put("label", g.label ?: g.name).put("hidden", g.hidden).put("count", g.count))
            }
        }).toString()
        "hideGroup" -> done { channels.setGroupHidden(playlistId, need(f, "name"), f["hidden"] == "1") }
        "renameGroup" -> done { channels.renameGroup(playlistId, need(f, "name"), f["label"]?.trim()?.takeIf { it.isNotEmpty() }) }
        "moveGroup" -> done {
            val names = channels.allGroups(playlistId).first().map { it.name }.toMutableList()
            val from = names.indexOf(need(f, "name"))
            val to = if (from < 0) from else (from + (f["by"]?.toIntOrNull() ?: 0)).coerceIn(0, names.lastIndex)
            if (from >= 0 && to != from) {
                names.add(to, names.removeAt(from))
                channels.reorderGroups(playlistId, names)
            }
        }
        "channels" -> {
            val favorites = channels.favoriteKeys(playlistId).first()
            JSONObject().put("channels", JSONArray().apply {
                channels.list(playlistId, Category.Group(need(f, "group")), includeHidden = true).forEach { c ->
                    put(JSONObject().put("key", c.stableKey).put("name", c.name).put("hidden", c.hidden).put("favorite", c.stableKey in favorites))
                }
            }).toString()
        }
        "hideChannel" -> done { channels.setHidden(playlistId, listOf(need(f, "key")), f["hidden"] == "1") }
        "renameChannel" -> done {
            val c = channels.byKey(playlistId, need(f, "key")) ?: return@done
            val name = f["name"]?.trim().orEmpty()
            if (name.isEmpty()) channels.restoreChannelName(c) else channels.renameChannel(c, name)
        }
        "favorite" -> JSONObject().put("favorite", channels.toggleFavorite(playlistId, need(f, "key"))).toString()
        "backup" -> backup()
        "restore" -> done { restore(need(f, "json")) }
        "addGuide" -> need(f, "url").trim().let { url -> if (url.startsWith("http://") || url.startsWith("https://")) done { addGuide(url) } else ERROR }
        else -> ERROR
    }

    private inline fun done(block: () -> Unit): String {
        block()
        return """{"ok":true}"""
    }

    private fun need(f: Map<String, String>, key: String): String = f[key] ?: throw IllegalArgumentException(key)

    private companion object {
        const val ERROR = """{"error":"unknown"}"""
    }
}

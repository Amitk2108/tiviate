package app.tiviate.data.update

import org.json.JSONObject

/**
 * "What's new" after an update: a few lines about this version from assets/whats_new.json ({"0.9.28": [{"title", "text"}]}),
 * in English there and translated on screen like every other text.
 */
object WhatsNew {
    data class Item(val title: String, val text: String)

    const val ASSET = "whats_new.json"

    /**
     * [version]'s items; none when the file doesn't name it or can't be read. [newestIfMissing]: the Play build numbers its
     * versions its own way ("1.4.0"), and takes the newest entry (the first in the file).
     */
    fun items(json: String, version: String, newestIfMissing: Boolean = false): List<Item> = runCatching {
        val all = JSONObject(json)
        val list = all.optJSONArray(version) ?: (if (newestIfMissing) all.keys().asSequence().firstOrNull()?.let(all::optJSONArray) else null) ?: return emptyList()
        (0 until list.length()).map { list.getJSONObject(it) }.map { Item(it.getString("title"), it.optString("text")) }
    }.getOrDefault(emptyList())

    /**
     * Shown once per update: not on a fresh install ([updated] false and nothing seen yet), not again for a version already
     * seen, never when turned off. [updated]: the app was installed before this version came (an update, not a new install).
     */
    fun due(seen: Int, current: Int, updated: Boolean, enabled: Boolean): Boolean = enabled && current > seen && (seen > 0 || updated)
}

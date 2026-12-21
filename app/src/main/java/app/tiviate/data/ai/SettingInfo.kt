package app.tiviate.data.ai

import app.tiviate.data.AppSettings
import app.tiviate.data.Labelled

/**
 * One Settings row the assistant knows (SettingsCatalogue.kt): its [id] is the row's test tag, [label] and [caption]
 * the English texts the screen translates, [section] and [heading] where it is. [change]: how the assistant may
 * change it; null when it can only explain it and open it (rows with more to them, and the PIN, profiles and keys).
 */
internal data class SettingInfo(
    val id: String,
    val label: String,
    val section: String,
    val heading: String?,
    val caption: String?,
    val change: Change? = null,
    /** What has to happen after a change, as the row itself does it (SettingsExtras.kt). */
    val after: (suspend (app.tiviate.AppGraph, android.content.Context, AppSettings) -> Unit)? = null,
)

internal sealed interface Change {
    class Switch(val get: (AppSettings) -> Boolean, val set: (AppSettings, Boolean) -> AppSettings) : Change

    /** [choices]: each value with the English words the screen shows for it. */
    class Choice(val choices: List<Pair<String, String>>, val get: (AppSettings) -> String, val set: (AppSettings, String) -> AppSettings) : Change
}

/** An enum's values with their English names, for [Change.Choice]. */
internal fun <E : Enum<E>> choices(entries: List<E>): List<Pair<String, String>> =
    entries.map { it.name to ((it as? Labelled)?.english ?: it.name.lowercase().replace('_', ' ')) }

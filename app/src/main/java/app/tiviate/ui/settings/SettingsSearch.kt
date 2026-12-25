package app.tiviate.ui.settings

import app.tiviate.data.ai.CATALOGUE
import app.tiviate.data.ai.SettingInfo
import app.tiviate.ui.t
import java.text.Normalizer

/**
 * Settings' search: the rows whose name, section, heading or help line hold every word typed, in the viewer's language
 * or in English (the catalogue Ask Tiviate uses). Rows whose name holds them all come first.
 */
internal fun searchSettings(query: String, all: List<SettingInfo> = CATALOGUE, tr: (String) -> String = ::t): List<SettingInfo> {
    val words = fold(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    fun text(vararg parts: String?) = fold(parts.filterNotNull().flatMap { listOf(it, tr(it)) }.joinToString(" "))
    return all.mapNotNull { info ->
        val name = text(info.label)
        val rest = text(info.section, info.heading, info.caption)
        when {
            words.all { it in name } -> 0 to info
            words.all { it in name || it in rest } -> 1 to info
            else -> null
        }
    }.sortedBy { it.first }.map { it.second }
}

/** Lower case without accents: "télé" finds "Télé" and "tele". */
private fun fold(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

/** A row's name as the list shows it ("Move everything to %s" has no device to name here). */
internal fun searchLabel(info: SettingInfo) = t(info.label).replace("%s", "…").replace("%d", "…")

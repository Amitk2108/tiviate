package app.tiviate.data.ai

import app.tiviate.data.AppSettings
import app.tiviate.data.BufferPreset
import app.tiviate.data.ChannelSort
import app.tiviate.data.FontSize
import app.tiviate.data.UpDownMode

/**
 * Settings rows whose button does more than change one field (owner, 21 Dec: "Language, buffer… should be changeable
 * too"): how the assistant changes each, and what has to happen after ([SettingInfo.after]), as the row itself does.
 * The rest stay "open only": they ask for a permission or a folder, or show a list to choose from.
 */
internal val SETTINGS_EXTRA: Map<String, Pair<Change, (suspend (app.tiviate.AppGraph, android.content.Context, AppSettings) -> Unit)?>> = mapOf(
    "setting_language" to (
        Change.Choice(
            listOf("auto" to "TV's language") + app.tiviate.ui.I18n.LANGUAGES,
            { it.language ?: "auto" },
            { s, v -> s.copy(language = v.takeIf { it != "auto" }) },
        ) to null
        ),
    "setting_buffer" to (Change.Choice(choices(BufferPreset.entries), { it.bufferPreset.name }, { s, v -> s.copy(bufferPreset = BufferPreset.valueOf(v)) }) to null),
    "setting_banner_timeout" to (
        Change.Choice(listOf(3_000, 4_000, 6_000, 8_000).map { "$it" to "${it / 1000} s" }, { it.bannerTimeoutMs.toString() }, { s, v -> s.copy(bannerTimeoutMs = v.toInt()) }) to null
        ),
    "setting_guide_font_size" to (
        Change.Choice(
            listOf("auto" to "Like the rest of the app") + choices(FontSize.entries),
            { it.guideFontSize?.name ?: "auto" },
            { s, v -> s.copy(guideFontSize = if (v == "auto") null else FontSize.valueOf(v)) },
        ) to null
        ),
    "setting_updown" to (
        Change.Choice(
            listOf(UpDownMode.ZAP.name to "Up and Down change channel", UpDownMode.UP_NEXT_DOWN_OPTIONS.name to "Up shows what's next, Down opens the options"),
            { it.upDownMode.name },
            { s, v -> s.copy(upDownMode = UpDownMode.valueOf(v)) },
        ) to null
        ),
    "setting_ok_list" to (Change.Switch({ it.okOpensChannelList }, { s, v -> s.copy(okOpensChannelList = v, okShowsInfo = if (v) false else s.okShowsInfo) }) to null),
    "setting_ok_info" to (Change.Switch({ it.okShowsInfo }, { s, v -> s.copy(okShowsInfo = v, okOpensChannelList = if (v) false else s.okOpensChannelList) }) to null),
    "setting_favorites_sort" to (
        Change.Choice(choices(listOf(ChannelSort.MANUAL, ChannelSort.NAME, ChannelSort.NUMBER)), { it.favoritesSort.name }, { s, v -> s.copy(favoritesSort = ChannelSort.valueOf(v)) }) to null
        ),
    "setting_update_interval" to (
        Change.Choice(listOf(6, 12, 24).map { "$it" to "$it hours" }, { it.updateIntervalHours.toString() }, { s, v -> s.copy(updateIntervalHours = v.toInt()) }) to
            { _, context, s -> app.tiviate.data.sync.SyncScheduler.schedulePeriodic(context, s.updateIntervalHours) }
        ),
    "setting_search_history" to (
        Change.Switch({ it.searchHistoryOn }, { s, v -> s.copy(searchHistoryOn = v, recentSearches = if (v) s.recentSearches else emptyList()) }) to null
        ),
    "setting_programme_history" to (
        Change.Switch({ it.programmeHistoryOn }, { s, v -> s.copy(programmeHistoryOn = v, programmeHistory = if (v) s.programmeHistory else emptyList()) }) to null
        ),
    "setting_external" to (
        Change.Switch({ it.alwaysExternalPlayer }, { s, v -> s.copy(alwaysExternalPlayer = v) }) to
            { _, context, _ -> app.tiviate.player.ExternalPlayer.forget(context) }
        ),
    "setting_phone_guide_minutes" to (
        Change.Choice(listOf(60, 90, 120, 180).map { "$it" to "$it min" }, { it.phoneGuideMinutes.toString() }, { s, v -> s.copy(phoneGuideMinutes = v.toInt()) }) to null
        ),
    "setting_plain_names" to (
        Change.Switch({ it.plainChannelNames }, { s, v -> s.copy(plainChannelNames = v) }) to
            { graph, _, s -> graph.playlists.applyPlainNames(s.plainChannelNames) }
        ),
    "setting_loose_guide" to (
        Change.Switch({ it.looseGuideMatch }, { s, v -> s.copy(looseGuideMatch = v) }) to
            { graph, _, s -> graph.playlists.relinkGuides(s.looseGuideMatch, s.guideIdOnly) }
        ),
    "setting_guide_id_only" to (
        Change.Switch({ it.guideIdOnly }, { s, v -> s.copy(guideIdOnly = v) }) to
            { graph, _, s -> graph.playlists.relinkGuides(s.looseGuideMatch, s.guideIdOnly) }
        ),
    "setting_skip_hidden" to (
        Change.Switch({ it.skipHiddenGroups }, { s, v -> s.copy(skipHiddenGroups = v) }) to
            { graph, _, _ -> runCatching { graph.playlists.syncAll() } }
        ),
)

/** Every Settings row the assistant knows, with [SETTINGS_EXTRA] made changeable. */
internal val CATALOGUE: List<SettingInfo> by lazy {
    SETTINGS_CATALOGUE.map { info -> SETTINGS_EXTRA[info.id]?.let { (change, after) -> info.copy(change = change, after = after) } ?: info }
}

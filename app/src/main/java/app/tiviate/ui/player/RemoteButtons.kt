package app.tiviate.ui.player

import android.view.KeyEvent
import app.tiviate.ui.organise.OPTION_CARD_TITLES

/**
 * Settings → Remote buttons: the remote's extra buttons, each given its own action in fullscreen. OK, the arrows,
 * Back, CH± and the number keys keep theirs, so moving around can never be lost. A button without a choice does
 * what it always did.
 */
object RemoteButtons {
    /** Key code and its English label (translated where shown). */
    val KEYS: List<Pair<Int, String>> = listOf(
        KeyEvent.KEYCODE_PROG_RED to "Red button",
        KeyEvent.KEYCODE_PROG_GREEN to "Green button",
        KeyEvent.KEYCODE_PROG_YELLOW to "Yellow button",
        KeyEvent.KEYCODE_PROG_BLUE to "Blue button",
        KeyEvent.KEYCODE_MENU to "Menu",
        KeyEvent.KEYCODE_INFO to "Info",
        KeyEvent.KEYCODE_GUIDE to "Guide",
        KeyEvent.KEYCODE_LAST_CHANNEL to "Last channel",
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "Play / Pause",
        KeyEvent.KEYCODE_MEDIA_STOP to "Stop",
        KeyEvent.KEYCODE_MEDIA_RECORD to "Record",
        KeyEvent.KEYCODE_SEARCH to "Search",
        KeyEvent.KEYCODE_BOOKMARK to "Bookmark",
        KeyEvent.KEYCODE_CAPTIONS to "Subtitles",
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK to "Audio",
        KeyEvent.KEYCODE_SETTINGS to "Settings",
        // Seek in catch-up and paused live TV unless given another action here.
        KeyEvent.KEYCODE_MEDIA_REWIND to "Rewind",
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to "Fast forward",
    )

    const val NOTHING = "nothing"
    const val OPTIONS = "options"
    const val INFO = "info"
    const val GROUPS = "groups"
    const val EXIT = "exit"

    /** The actions: a few of the player's own, then its option cards (by tag), which run exactly as the card does. */
    val ACTIONS: List<Pair<String, String>> = listOf(NOTHING to "Nothing", OPTIONS to "Player options", INFO to "Info bar", GROUPS to "Groups", EXIT to "Exit Tiviate") +
        listOf(
            "option_channels", "option_guide", "option_archive", "option_previous", "option_playpause", "option_audio", "option_subtitles", "option_audio_sync",
            "option_display", "option_zoom", "option_quality", "option_stats", "option_sleep", "option_multiview", "option_record",
            "option_favorite", "option_pip", "option_external", "option_channel", "option_search", "option_settings",
        ).map { it to (OPTION_CARD_TITLES[it] ?: it) }

    /** The English label of [action] (the caller translates it). */
    fun label(action: String?): String = ACTIONS.firstOrNull { it.first == action }?.second ?: "Default"

    /** Stored as "keyCode=action" strings. */
    fun encode(map: Map<Int, String>): Set<String> = map.map { (code, action) -> "$code=$action" }.toSet()

    fun decode(entries: Set<String>): Map<Int, String> = entries.mapNotNull { e ->
        val code = e.substringBefore('=').toIntOrNull() ?: return@mapNotNull null
        val action = e.substringAfter('=', "").takeIf { a -> ACTIONS.any { it.first == a } } ?: return@mapNotNull null
        code to action
    }.toMap()
}

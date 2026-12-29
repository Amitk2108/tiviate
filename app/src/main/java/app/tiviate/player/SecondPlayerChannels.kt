package app.tiviate.player

import android.content.Context

/** Channels the viewer gave the second player (Options → Player): they start on it until changed back. */
internal object SecondPlayerChannels {
    private const val PREFS = "second_player"
    private const val KEY = "channels"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun chosen(context: Context, channelKey: String): Boolean = channelKey in prefs(context).getStringSet(KEY, emptySet()).orEmpty()

    fun choose(context: Context, channelKey: String, secondPlayer: Boolean) {
        val now = prefs(context).getStringSet(KEY, emptySet()).orEmpty()
        prefs(context).edit().putStringSet(KEY, if (secondPlayer) now + channelKey else now - channelKey).apply()
    }
}

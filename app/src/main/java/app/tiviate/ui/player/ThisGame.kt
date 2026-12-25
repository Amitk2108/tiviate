package app.tiviate.ui.player

import app.tiviate.AppGraph
import app.tiviate.data.db.ChannelEntity

/** The player's "This game": what the playing channel shows, and each channel found for it with why (null: the guide's own). */
data class ThisGame(val title: String, val channels: List<Pair<ChannelEntity, String?>>)

/**
 * The game [channel] shows now or within 15 minutes, with the other channels showing it: from the scores board while
 * scores are on, else from the TV guide (the same programme on other channels). Null when there is no other channel.
 */
internal suspend fun thisGame(graph: AppGraph, channel: ChannelEntity): ThisGame? {
    val board = graph.scores.gameOn(channel)
    val found = board?.let { g -> ThisGame(app.tiviate.ui.search.gameName(g), g.channels.map { it.channel to app.tiviate.ui.search.whyText(it) }) }
        ?: graph.channels.sports(channel.playlistId).onNow.firstOrNull { g -> g.channels.any { it.stableKey == channel.stableKey } }
            ?.let { g -> ThisGame(g.programme.title, g.channels.map { it to null }) }
    return found?.takeIf { f -> f.channels.any { it.first.stableKey != channel.stableKey } }
}

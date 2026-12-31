package app.tiviate.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import app.tiviate.data.NowNext
import app.tiviate.player.PlaybackEngine
import app.tiviate.player.SeekInfo
import kotlinx.coroutines.delay

/** A stream's clock is only good to a segment: just before a start already counts as that programme. */
internal const val SLACK_MS = 10_000L

/** When what is on screen aired, for live TV moved back in; null at the live edge. */
internal fun playedAtMs(info: SeekInfo?, nowMs: Long): Long? {
    if (info == null || !info.live || !info.rewound) return null
    val behind = info.durationMs - info.positionMs
    return if (behind < 10_000) null else nowMs - behind
}

/** The place in the rewind window where [startMs] aired; null when the window no longer reaches it. */
internal fun startInWindow(info: SeekInfo?, startMs: Long, nowMs: Long): Long? {
    if (info == null || !info.live) return null
    // The live picture too runs behind the window's end (the player's own buffer, about 30 s).
    val at = nowMs - (info.durationMs - info.positionMs)
    return (info.positionMs - (at - startMs)).takeIf { startMs <= at && it >= 0 }
}

/** Moves in the rewind window to [startMs] and plays on; false when the window doesn't reach back that far. */
internal fun seekToStart(engine: PlaybackEngine, startMs: Long): Boolean {
    val at = startInWindow(engine.seekInfo(), startMs, System.currentTimeMillis()) ?: return false
    engine.seekTo(at)
    if (engine.state.value.isPaused) engine.togglePause()
    return true
}

/** After a zap: [seekToStart] once [channelKey] plays. Null when it never got a rewind window to move in. */
internal suspend fun seekToStartWhenPlaying(engine: PlaybackEngine, channelKey: String, startMs: Long): Boolean? {
    repeat(60) {
        val state = engine.state.value
        if (state.channelKey == channelKey && state.isPlaying && engine.seekInfo()?.live == true) return seekToStart(engine, startMs)
        delay(250)
    }
    return null
}

/** The programmes at the time being watched; [onAir] at the live edge. */
data class Watched(val info: NowNext?, val atMs: Long?)

@Composable
fun rememberWatched(engine: PlaybackEngine, ref: String?, onAir: NowNext?, load: suspend (String, Long) -> NowNext): Watched {
    val watched by produceState<Pair<String?, Watched>?>(null, engine, ref) {
        var loaded: NowNext? = null
        var from = 0L
        var until = 0L
        while (true) {
            val at = playedAtMs(engine.seekInfo(), System.currentTimeMillis())
            if (at == null || ref == null) value = null
            else {
                val look = at + SLACK_MS
                if (look < from || look >= until) {
                    val found = load(ref, look)
                    loaded = found
                    from = found.now?.startMs ?: look
                    until = found.now?.stopMs ?: (look + 60_000)
                }
                value = ref to Watched(loaded, at)
            }
            delay(500)
        }
    }
    // Right after a zap the state still holds the channel before.
    return watched?.takeIf { it.first == ref }?.second ?: Watched(onAir, null)
}

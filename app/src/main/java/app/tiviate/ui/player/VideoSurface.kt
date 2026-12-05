package app.tiviate.ui.player

import android.app.Activity
import android.graphics.Color
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import app.tiviate.data.DisplayMode
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.tiviate.player.PlaybackEngine

/**
 * The video. A SurfaceView (PlayerView's default) is composited by the display hardware, which is
 * the smoothest path on TV chips. Switching channels keeps the last picture on screen (see
 * [PlayerSurface]). Display mode and zoom size the view itself (see [videoFrame]); the video is
 * stretched into it.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(engine: PlaybackEngine, mode: DisplayMode, zoomPercent: Int, videoWidth: Int, videoHeight: Int, modifier: Modifier = Modifier, blackOnSwitch: Boolean = false, textureView: Boolean = false, twoSurface: Boolean = false, onFreeze: (Boolean) -> Unit = {}) {
    BoxWithConstraints(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val frame = videoFrame(mode, zoomPercent, constraints.maxWidth, constraints.maxHeight, videoWidth, videoHeight)
        val size = with(LocalDensity.current) { DpSize(frame.width.toDp(), frame.height.toDp()) }
        PlayerSurface(engine, Modifier.requiredSize(size), blackOnSwitch, videoWidth, videoHeight, textureView, twoSurface, onFreeze)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerSurface(engine: PlaybackEngine, modifier: Modifier, blackOnSwitch: Boolean, videoWidth: Int, videoHeight: Int, textureView: Boolean, twoSurface: Boolean, onFreeze: (Boolean) -> Unit) {
    val playback by engine.state.collectAsStateWithLifecycle()

    if (blackOnSwitch || textureView || !twoSurface) {
        // The simple path: one surface, rebuilt when the render type changes. A TextureView keeps
        // its last picture across a switch by itself; a black switch asks for the flash anyway.
        key(textureView) {
            PlayerViewHost(engine, textureView, videoWidth, videoHeight, blackOnSwitch, Modifier.fillMaxSize())
        }
        // Release the engine's hold on the switch (the surface is already in place).
        LaunchedEffect(playback.channelKey) { engine.surfaceReady() }
        return
    }

    // Two holders alternate. A switch activates the other holder (hidden until its first frame),
    // and the decoder writes the new stream there — its warm-up (uninitialized green/black
    // buffers) never reaches the screen. The retired holder's surface is never written again, so
    // its last picture stays on screen: the continuity a TextureView has, on the hardware path.
    // (A PixelCopy snapshot can't do this: the compositor copies whenever it likes, on this kind
    // of device usually after the decoder flush, freezing the green buffer instead.)
    var holder by remember { mutableStateOf(0) }
    var shownKey by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf(false) }

    LaunchedEffect(playback.channelKey) {
        val k = playback.channelKey ?: return@LaunchedEffect
        if (k == shownKey) return@LaunchedEffect
        if (shownKey != null) {
            // Any switch keeps the last picture on screen until the new frame: hold the spinner
            // regardless of whether we rotate (the spinner must not flash on a rapid re-zap).
            onFreeze(true)
            if (!waiting) {
                // The live holder has a picture: rotate so it retires with its last frame on
                // screen. The new live holder's update() calls surfaceReady() to start the stream.
                holder = 1 - holder
                waiting = true
            } else {
                // Still waiting for the live holder's first frame. Rotating now would expose the
                // half-drawn holder's warm-up buffer (black/green) — the flash seen while zapping.
                // Keep the same holder (hidden) and start the newest stream here: no update() runs
                // because live/waiting did not change, so surfaceReady() must be called.
                engine.surfaceReady()
            }
        }
        shownKey = k
    }
    // The new channel drew (or failed): show it, retire the old surface.
    LaunchedEffect(playback.firstFrame, playback.issue, shownKey) {
        if (!waiting) return@LaunchedEffect
        when {
            playback.issue != null -> { waiting = false; onFreeze(false) }
            playback.firstFrame -> {
                kotlinx.coroutines.delay(300)
                waiting = false
                onFreeze(false)
            }
            // Safety: never let a switch hide the picture for good (e.g. no first-frame callback).
            else -> { kotlinx.coroutines.delay(6_000); waiting = false; onFreeze(false) }
        }
    }

    Box(modifier) {
        SurfaceHolder(engine, live = holder == 0, waiting = waiting, Modifier.fillMaxSize())
        SurfaceHolder(engine, live = holder == 1, waiting = waiting, Modifier.fillMaxSize())
    }
}

/**
 * One slot of the two-surface rotation. Once its view exists it is kept for good: while dormant it
 * just shows its last frame (or is hidden, retired). While a switch is in flight the retired
 * holder is forced above the live one (zIndex): it is the last-frame mask that covers the new
 * stream's warm-up, wherever the compositor would otherwise stack the two surfaces.
 */
@OptIn(UnstableApi::class)
@Composable
private fun SurfaceHolder(engine: PlaybackEngine, live: Boolean, waiting: Boolean, modifier: Modifier) {
    var created by remember { mutableStateOf(false) }
    if (created || live) {
        AndroidView(
            modifier = modifier.zIndex(if (waiting && !live) 1f else 0f),
            factory = { context ->
                PlayerView(context).apply {
                    useController = false
                    setKeepContentOnPlayerReset(true)
                    setShutterBackgroundColor(Color.BLACK)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    isFocusable = false
                    engine.bindView(this)
                }.also { created = true }
            },
            update = {
                it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                it.setKeepContentOnPlayerReset(true)
                // Subtitles follow the TV's caption style (Settings → Accessibility → Captions).
                it.subtitleView?.setUserDefaultStyle()
                it.subtitleView?.setUserDefaultTextSize()
                // Visibility, not alpha. SurfaceView ignores its view's alpha at the compositor
                // (setUseAlpha is never set), so a retired holder "hidden" with alpha still
                // covers the screen whenever the compositor stacks it on top: the frozen old
                // channel stayed visible while the new one played underneath. While the switch
                // is in flight the retired holder stays VISIBLE on purpose — its last frame is
                // the continuity mask, and zIndex() keeps it above the live holder. Once the
                // new frame is out, INVISIBLE retires it for real; switchTargetView() has
                // already detached the player, so destroying its surface costs nothing.
                // The live holder must stay VISIBLE even while waiting for its first frame —
                // the decoder needs its surface to render into.
                val show = live || waiting
                it.visibility =
                    if (show) android.view.View.VISIBLE else android.view.View.INVISIBLE
                if (live) {
                    // Explicitly re-point the player at this holder on every switch. setPlayer()
                    // alone is a no-op once the view already holds the same player, which left the
                    // video stuck on the last-bound holder from the second switch on.
                    engine.switchView(it)
                    engine.surfaceReady() // the player's surface now points here: the new stream may start
                }
            },
            // Detach from the shared player when this view goes away (guide ⇄ fullscreen hand-over).
            onRelease = { it.player = null },
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerViewHost(engine: PlaybackEngine, textureView: Boolean, videoWidth: Int, videoHeight: Int, blackOnSwitch: Boolean, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            (if (textureView) android.view.LayoutInflater.from(context)
                .inflate(app.tiviate.R.layout.player_view_texture, null) as PlayerView
            else PlayerView(context)).apply {
                useController = false
                setKeepContentOnPlayerReset(true)
                setShutterBackgroundColor(Color.BLACK)
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                isFocusable = false
                engine.bindView(this)
            }
        },
        update = {
            it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            // Buffers at the stream's own size: resizing (guide ⇄ fullscreen) is then done by the display
            // hardware, without the decoder having to follow every step. Only when the size really changed:
            // setFixedSize rebuilds the surface buffer, and a rebuilt buffer is a visible hitch when switching channels.
            val holder = (it.videoSurfaceView as? android.view.SurfaceView)?.holder
            if (holder != null && videoWidth > 0 && videoHeight > 0) {
                val frame = holder.surfaceFrame
                if (frame.width() != videoWidth || frame.height() != videoHeight) holder.setFixedSize(videoWidth, videoHeight)
            }
            // Keep the last picture while the next channel loads, unless "black screen while switching" is on.
            it.setKeepContentOnPlayerReset(!blackOnSwitch)
            it.subtitleView?.setUserDefaultStyle()
            it.subtitleView?.setUserDefaultTextSize()
        },
        // Detach from the shared player when this view goes away (guide ⇄ fullscreen hand-over).
        onRelease = { it.player = null },
    )
}

/**
 * Keeps the TV from dimming or starting its screen saver while [on]: while something plays, on whichever screen
 * shows it (one switch, so moving between screens can't turn it off). Android TV asks apps not to do this while paused.
 */
@Composable
fun KeepScreenOn(on: Boolean) {
    val activity = LocalContext.current as? Activity
    DisposableEffect(activity, on) {
        if (on) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

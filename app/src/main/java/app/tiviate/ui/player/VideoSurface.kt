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

    // Two holders with asymmetric roles, fixed by composition order. The display holder is
    // composed last, so the compositor stacks it on top — surface z is fixed at insertion and
    // cannot be changed at runtime: alpha never reaches the compositor, Compose zIndex() does
    // not reorder surface layers, and INVISIBLE destroys the surface (all three were tried and
    // verified against SurfaceFlinger). Every switch therefore sends the player to the scratch
    // holder (composed first, below the display): the new stream warms up there, its garbage
    // frames never touching the display, whose frozen last frame stays on screen. When the
    // first frame is out, the player moves back to the display. Neither surface is ever
    // destroyed — on SoCs whose decoder feeds a hardware video plane (Mi TV MStar) destroying
    // a surface severs the decoder's output for good (black picture, HEVC never recovers).
    var warmup by remember { mutableStateOf(false) } // the player is on the scratch holder
    var shownKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(playback.channelKey) {
        val k = playback.channelKey ?: return@LaunchedEffect
        if (k == shownKey) return@LaunchedEffect
        if (shownKey != null) {
            // Any switch keeps the last picture on screen until the new frame: hold the spinner
            // (it must not flash on a rapid re-zap either).
            onFreeze(true)
            if (!warmup) {
                // The player sits on the display: send it to the scratch holder (below) and
                // start the new stream there. The scratch's update() runs when it composes and
                // does the actual move and start.
                warmup = true
            } else {
                // Re-zap while the scratch is still warming: it stays the warm-up target and
                // the newest stream starts on it — no state changed, so no update() runs and
                // surfaceReady() must be called directly.
                engine.surfaceReady()
            }
        }
        shownKey = k
    }
    // The new channel drew (or failed): move the player back to the display.
    LaunchedEffect(playback.firstFrame, playback.issue, shownKey) {
        if (!warmup) return@LaunchedEffect
        when {
            playback.issue != null -> { warmup = false; onFreeze(false) }
            playback.firstFrame -> {
                kotlinx.coroutines.delay(300)
                warmup = false
                onFreeze(false)
            }
            // Safety: never leave the player off the display for good (e.g. a stream with no
            // first-frame callback and no error).
            else -> { kotlinx.coroutines.delay(6_000); warmup = false; onFreeze(false) }
        }
    }

    Box(modifier) {
        // Scratch first → bottom of the stack. Created with the first switch; from then on the
        // decoder's warm-up never touches the screen.
        SurfaceHolder(engine, display = false, live = warmup, Modifier.fillMaxSize())
        // Display second → top of the stack. Created with the screen itself; the picture the
        // viewer sees is always this holder's.
        SurfaceHolder(engine, display = true, live = !warmup, Modifier.fillMaxSize())
    }
}

/**
 * One slot of the asymmetric two-surface scheme. The display holder is bound to the player right
 * away and owns the screen; the scratch holder is only ever bound through switchView() when it
 * goes live. Both keep their last frame when dormant — the display's is the continuity mask the
 * viewer watches while the new stream warms up on the scratch below it.
 */
@OptIn(UnstableApi::class)
@Composable
private fun SurfaceHolder(engine: PlaybackEngine, display: Boolean, live: Boolean, modifier: Modifier) {
    var created by remember { mutableStateOf(false) }
    if (created || live) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                PlayerView(context).apply {
                    useController = false
                    setKeepContentOnPlayerReset(true)
                    setShutterBackgroundColor(Color.BLACK)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    isFocusable = false
                    // Only the display is bound here. Binding the scratch too would leave the
                    // display holding a stale player reference, and PlayerView.setPlayer()
                    // early-returns when the view already holds the player — the move back to
                    // the display would silently fail and the video would stay on the scratch.
                    if (display) engine.bindView(this)
                }.also { created = true }
            },
            update = {
                it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                it.setKeepContentOnPlayerReset(true)
                // Subtitles follow the TV's caption style (Settings → Accessibility → Captions).
                it.subtitleView?.setUserDefaultStyle()
                it.subtitleView?.setUserDefaultTextSize()
                if (live) {
                    // Explicitly re-point the player at this holder. setPlayer() alone is a
                    // no-op once the view already holds the same player, so a plain re-bind
                    // would leave the video on the other surface.
                    engine.switchView(it)
                    engine.surfaceReady() // the player's surface now points here: the stream may start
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

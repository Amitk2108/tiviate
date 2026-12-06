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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    if (blackOnSwitch || textureView || !twoSurface) {
        // The simple path: one surface, rebuilt when the render type changes. A TextureView keeps
        // its last picture across a switch by itself; a black switch asks for the flash anyway.
        key(textureView) {
            PlayerViewHost(engine, textureView, videoWidth, videoHeight, blackOnSwitch, modifier)
        }
        // Release the engine's hold on the switch (the surface is already in place). Observing the
        // flow directly instead of collectAsStateWithLifecycle: nothing else here reads playback
        // state, so playback changes must not recompose this AndroidView mid-layout (Compose test
        // crash: "performMeasureAndLayout called during measure layout").
        LaunchedEffect(engine) {
            engine.state.map { it.channelKey }.distinctUntilChanged().collect { engine.surfaceReady() }
        }
        return
    }

    // Only the two-surface path needs the playback state (first frame / buffering / issue).
    val playback by engine.state.collectAsStateWithLifecycle()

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
    LaunchedEffect(playback.firstFrame, playback.isBuffering, playback.issue, shownKey) {
        if (!waiting) return@LaunchedEffect
        when {
            playback.issue != null -> { waiting = false; onFreeze(false) }
            // The new picture is out AND the player has settled. Releasing on the first frame alone
            // flashes the spinner again on slow links: after the first frame the player often dips
            // back into BUFFERING while the next HLS segment loads (measured on a Mi TV), and the
            // retired holder would already be gone. Hold until the player leaves BUFFERING.
            playback.firstFrame && !playback.isBuffering -> {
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
 * just shows its last frame (or is hidden, retired). A live holder stays invisible until its first
 * frame — that is what keeps the decoder warm-up off the screen.
 */
@OptIn(UnstableApi::class)
@Composable
private fun SurfaceHolder(engine: PlaybackEngine, live: Boolean, waiting: Boolean, modifier: Modifier) {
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
                    engine.bindView(this)
                }.also { created = true }
            },
            update = {
                it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                it.setKeepContentOnPlayerReset(true)
                // Subtitles follow the TV's caption style (Settings → Accessibility → Captions).
                it.subtitleView?.setUserDefaultStyle()
                it.subtitleView?.setUserDefaultTextSize()
                // live+waiting: new surface, hidden until its first frame. dormant+switching: the
                // retired surface still shows the last picture. live+drawing: on screen. dormant+done: hidden.
                // Hiding uses alpha, not visibility: INVISIBLE destroys the SurfaceView's surface —
                // the decoder would have nothing to render into (black picture, audio keeps going).
                // Alpha (API 26+) only fades the layer; the surface stays alive and keeps drawing.
                val hide = live == waiting
                val sv = it.videoSurfaceView as? android.view.SurfaceView
                if (sv != null && android.os.Build.VERSION.SDK_INT >= 26) sv.setAlpha(if (hide) 0f else 1f)
                else it.visibility = if (hide) android.view.View.INVISIBLE else android.view.View.VISIBLE
                if (live) engine.surfaceReady() // the player's surface points here: the new stream may start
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

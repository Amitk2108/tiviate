package app.tiviate.ui.player

import android.app.Activity
import android.graphics.Color
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.testTag
import app.tiviate.data.DisplayMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tiviate.data.SubtitleBackground
import app.tiviate.data.SubtitlePosition
import app.tiviate.data.SubtitleSize
import app.tiviate.player.PlaybackEngine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The video. A SurfaceView (PlayerView's default) is composited by the display hardware, which is
 * the smoothest path on TV chips. The last frame stays visible while switching channels.
 * Display mode and zoom size the view itself (see [videoFrame]); the video is stretched into it.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(engine: PlaybackEngine, mode: DisplayMode, zoomPercent: Int, videoWidth: Int, videoHeight: Int, modifier: Modifier = Modifier, blackOnSwitch: Boolean = false, textureView: Boolean = false) {
    BoxWithConstraints(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val frame = videoFrame(mode, zoomPercent, constraints.maxWidth, constraints.maxHeight, videoWidth, videoHeight)
        val size = with(LocalDensity.current) { DpSize(frame.width.toDp(), frame.height.toDp()) }
        PlayerSurface(engine, Modifier.requiredSize(size), blackOnSwitch, videoWidth, videoHeight, textureView)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerSurface(engine: PlaybackEngine, modifier: Modifier, blackOnSwitch: Boolean, videoWidth: Int = 0, videoHeight: Int = 0, textureView: Boolean = false) {
    val graph = app.tiviate.ui.LocalGraph.current
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(graph.settings.latest)
    // AI subtitles (Settings → AI assistant, off by default): the player's own lines hide and the translated ones show.
    val ai = settings.aiService != app.tiviate.data.ai.AiService.OFF && engine is app.tiviate.player.Media3Engine
    val live = ai && settings.aiLiveSubtitles
    val pictures by androidx.compose.runtime.remember(engine) { engine.state.map { it.pictureSubtitles }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val translating = ai && settings.aiSubtitles
    // With live subtitles on, the words come from the sound (and are translated there when that's on too), not the channel's lines.
    if (translating && !live) {
        androidx.compose.runtime.DisposableEffect(engine) {
            val media3 = engine as app.tiviate.player.Media3Engine
            val hook: (String?) -> Unit = graph.subtitleTranslator::onCues
            media3.onCueText = hook
            onDispose { if (media3.onCueText === hook) { media3.onCueText = null; graph.subtitleTranslator.clear() } }
        }
    }
    val translated by graph.subtitleTranslator.text.collectAsStateWithLifecycle()
    val original by graph.subtitleTranslator.original.collectAsStateWithLifecycle()
    val heard by app.tiviate.data.ai.LiveCaptions.text.collectAsStateWithLifecycle()
    androidx.compose.foundation.layout.Box(modifier) {
    // The view type is part of the factory: toggling the setting rebuilds the one surface (a rare, deliberate change).
    androidx.compose.runtime.key(textureView) {
    AndroidView(
        modifier = Modifier.matchParentSize(),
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
            // Subtitles follow the TV's caption style (Settings → Accessibility → Captions) unless Tiviate's own is chosen (#165).
            it.subtitleView?.applyLook(settings.subtitleSize, settings.subtitlePosition, settings.subtitleBackground, if (pictures) settings.pictureSubtitleShift else null)
            it.subtitleView?.visibility = if (translating || live) android.view.View.INVISIBLE else android.view.View.VISIBLE
        },
        // Detach from the shared player when this view goes away (guide ⇄ fullscreen hand-over).
        onRelease = { it.player = null },
    )
    }
    val line = when {
        live && translating -> translated
        live -> heard
        translating -> translated
        else -> null
    }
    // Discussion #175: with "Show the original above the translation" the original keeps its small line on top from the
    // moment it shows, and the translation comes under it (it took the original's place, then moved it up).
    val source = if (settings.aiSubtitlesBilingual && translating) (if (live) heard else original) else null
    val main = if (source != null) line?.takeIf { it != source } else line
    if (main != null || source != null) TranslatedSubtitle(main, source, settings.subtitleSize, settings.subtitlePosition, settings.subtitleBackground, settings.aiTranslationColor)
    }
}

/** An AI-translated subtitle line, drawn where the player's own would be, in Tiviate's subtitle look. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.TranslatedSubtitle(
    line: String?, original: String?, size: SubtitleSize, position: SubtitlePosition, background: SubtitleBackground,
    translationColor: app.tiviate.data.SubtitleColor = app.tiviate.data.SubtitleColor.TV,
) {
    val context = LocalContext.current
    // Discussion #175: the TV's caption style (Settings → Accessibility → Captions) colours these lines too, as it does the
    // player's own subtitles, when the subtitle box is left on "TV setting".
    val tvStyle = androidx.compose.runtime.remember(context) {
        runCatching {
            val manager = context.getSystemService(android.content.Context.CAPTIONING_SERVICE) as android.view.accessibility.CaptioningManager
            if (manager.isEnabled) CaptionStyleCompat.createFromCaptionStyle(manager.userStyle) else null
        }.getOrNull()
    }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.matchParentSize()) {
        val heightPx = constraints.maxHeight
        val density = LocalDensity.current
        val textSp = with(density) { (heightPx * (size.fraction ?: 0.0533f)).toSp() }
        val bottom = with(density) { (heightPx * position.bottomFraction).toDp() }
        val box = when (background) {
            SubtitleBackground.NONE -> androidx.compose.ui.graphics.Color.Transparent
            SubtitleBackground.SEE_THROUGH -> androidx.compose.ui.graphics.Color(0x99000000)
            SubtitleBackground.TV -> tvStyle?.let { androidx.compose.ui.graphics.Color(it.backgroundColor) } ?: androidx.compose.ui.graphics.Color.Black
            else -> androidx.compose.ui.graphics.Color.Black
        }
        val tvColor = tvStyle?.takeIf { background == SubtitleBackground.TV }?.let { androidx.compose.ui.graphics.Color(it.foregroundColor) }
        val color = translationColor.argb?.let { androidx.compose.ui.graphics.Color(it) } ?: tvColor ?: androidx.compose.ui.graphics.Color.White
        val style = androidx.compose.ui.text.TextStyle(
            color = color, fontSize = textSp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            shadow = androidx.compose.ui.graphics.Shadow(androidx.compose.ui.graphics.Color.Black, blurRadius = 4f),
        )
        // Both lines shown: each kept on one line, down to 60 % of the size, so two long lines don't become four (#175).
        val oneLine = original != null && line != null
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val room = constraints.maxWidth - with(density) { (48 + 16).dp.roundToPx() }
        @Composable
        fun Line(text: String, lineStyle: androidx.compose.ui.text.TextStyle, tag: String) {
            val modifier = Modifier.background(box).padding(horizontal = 8.dp, vertical = 2.dp).testTag(tag)
            val fits = oneLine && measurer.measure(text, lineStyle, maxLines = 1, softWrap = false).size.width * 0.6f <= room
            if (fits) {
                androidx.compose.foundation.text.BasicText(
                    text, modifier, style = lineStyle, maxLines = 1,
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = lineStyle.fontSize * 0.6f, maxFontSize = lineStyle.fontSize, stepSize = 1.sp),
                )
            } else androidx.tv.material3.Text(text, modifier = modifier, style = lineStyle)
        }
        androidx.compose.foundation.layout.Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = bottom, start = 24.dp, end = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // The original a little smaller and greyer, so the translation stays the line that's read; in the TV's caption
            // colour when the translation has a colour of its own.
            original?.let {
                val originalColor = if (translationColor.argb != null) tvColor ?: androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color(0xFFD0D0D0)
                Line(it, style.copy(color = originalColor, fontSize = textSp * 0.85f), "ai_subtitle_original")
            }
            line?.let { Line(it, style, "ai_subtitle") }
        }
    }
}

/**
 * GitHub #165: Tiviate's subtitle size, height and box, each over the TV's caption setting. A chosen size or box also
 * overrides the channel's own (its fixed box, its sizes); left on "TV setting", subtitles look as the channel sends them.
 */
@OptIn(UnstableApi::class)
internal fun SubtitleView.applyLook(size: SubtitleSize, position: SubtitlePosition, background: SubtitleBackground, pictureShift: Int? = null) {
    captionStyle(background)?.let { setStyle(it) } ?: setUserDefaultStyle()
    size.fraction?.let { setFractionalTextSize(it) } ?: setUserDefaultTextSize()
    // Lifted as a whole: subtitles that place their own lines (WebVTT, closed captions, the #165 channels) ignore the
    // bottom padding, so "Higher" moved nothing on them. The lift follows the view's size (guide preview ⇄ fullscreen).
    setBottomPaddingFraction(SubtitlePosition.BOTTOM.bottomFraction)
    // GitHub #172: picture subtitles (DVB) follow their own setting, which can also move them down.
    val lift = pictureShift?.let { -it / 100f } ?: (position.bottomFraction - SubtitlePosition.BOTTOM.bottomFraction)
    setTag(app.tiviate.R.id.subtitle_lift, lift)
    if (getTag(app.tiviate.R.id.subtitle_lift_listener) == null) {
        setTag(app.tiviate.R.id.subtitle_lift_listener, true)
        addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ -> v.translationY = -((v.getTag(app.tiviate.R.id.subtitle_lift) as? Float) ?: 0f) * (bottom - top) }
    }
    translationY = -lift * height
    setApplyEmbeddedStyles(background == SubtitleBackground.TV)
    setApplyEmbeddedFontSizes(size == SubtitleSize.TV)
}

/** The caption style for a chosen box; null = the TV's own caption setting. */
@OptIn(UnstableApi::class)
internal fun captionStyle(background: SubtitleBackground): CaptionStyleCompat? = when (background) {
    SubtitleBackground.TV -> null
    SubtitleBackground.NONE -> CaptionStyleCompat(Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null)
    SubtitleBackground.BLACK -> CaptionStyleCompat(Color.WHITE, Color.BLACK, Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_NONE, Color.TRANSPARENT, null)
    SubtitleBackground.SEE_THROUGH -> CaptionStyleCompat(Color.WHITE, 0x99000000.toInt(), Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_NONE, Color.TRANSPARENT, null)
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

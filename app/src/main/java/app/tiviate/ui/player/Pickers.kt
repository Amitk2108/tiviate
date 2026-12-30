package app.tiviate.ui.player

import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import android.content.res.Configuration
import app.tiviate.ui.components.ListFocusRoom
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import app.tiviate.player.PlaybackEngine
import app.tiviate.player.PlaybackStats
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import app.tiviate.ui.t

/** [detail]: a second, smaller line (Sources: the link, its playlist and the size it played at, discussion #167). */
data class Choice(val label: String, val selected: Boolean, val detail: String? = null, val onClick: () -> Unit)

/** An on/off row under the choices, e.g. "Use this language for all channels". */
data class ToggleChoice(val label: String, val checked: Boolean, val onToggle: (Boolean) -> Unit)

/** A list of choices with the current one ticked, and an optional "for all channels" switch. */
@Composable
fun ChoiceDialog(
    title: String, choices: List<Choice>, toggle: ToggleChoice? = null, empty: String? = null, tag: String = "choice_dialog",
    /** A few words under the title (a warning, say). */
    message: String? = null,
    /** Phones: a tap above the sheet or dragging it down closes it (Back is the owner's, as on TV). */
    onDismiss: (() -> Unit)? = null,
    /** The row focused when none is ticked (multi-view: the first channel, past its layout rows). */
    initial: Int = 0,
) {
    val first = remember { FocusRequester() }
    val start = choices.indexOfFirst { it.selected }.takeIf { it >= 0 } ?: initial.coerceIn(0, (choices.size - 1).coerceAtLeast(0))
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Focus once the choices are there (multi-view's channels load after the list opens, GitHub #38; an "Empty" row
    // can be there before them), with the ticked row scrolled into the list first: a row far down isn't composed.
    LaunchedEffect(choices.size, start) {
        // Nothing to choose: the switch takes the remote, not the screen behind the dialog (Reddit, 5 Dec 2026).
        if (choices.isEmpty()) { if (toggle != null) focusSoon(first); return@LaunchedEffect }
        listState.scrollToItem((start - 2).coerceAtLeast(0))
        focusSoon(first)
    }
    val body: @Composable (Modifier) -> Unit = { listModifier ->
            Text(title, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            message?.let { Text(it, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)) }
            if (choices.isEmpty() && empty != null) Text(empty, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            LazyColumn(listModifier, state = listState, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = ListFocusRoom) {
                itemsIndexed(choices, key = { i, c -> "$i-${c.label}" }) { i, c ->
                    ChoiceRow(c.label, c.selected, (if (i == start) Modifier.focusRequester(first) else Modifier).testTag("choice_${c.label}"), c.onClick, c.detail)
                }
            }
            toggle?.let { t ->
                var checked by remember(t.checked) { mutableStateOf(t.checked) }
                FocusSurface(
                    onClick = { checked = !checked; t.onToggle(checked) },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).then(if (choices.isEmpty()) Modifier.focusRequester(first) else Modifier).testTag("picker_toggle"),
                    container = Tokens.Raised,
                    scale = 1.02f,
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(t.label, modifier = Modifier.weight(1f), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                        Text(if (checked) t("On") else t("Off"), style = AppTextStyle(color = if (checked) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                    }
                }
            }
    }
    if (app.tiviate.ui.components.usesBottomSheets()) {
        app.tiviate.ui.components.BottomSheet(onDismiss, tag) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) { body(Modifier.weight(1f, fill = false)) }
        }
        return
    }
    // A slow TV's screen behind can take the focus after the dialog asked for it, leaving nothing highlighted and the
    // remote stuck (GitHub #67, the crash question over the guide): for its first seconds the dialog takes it back.
    var holdsFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(20) {
            delay(250)
            if (!holdsFocus && (choices.isNotEmpty() || toggle != null)) runCatching { first.requestFocus() }
        }
    }
    Box(Modifier.fillMaxSize().background(Tokens.ScrimSoft).testTag(tag), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(560.dp).background(Tokens.Surface, Tokens.Shape).border(1.dp, Tokens.TileEdge, Tokens.Shape).padding(24.dp)
                .onFocusChanged { holdsFocus = it.hasFocus }
                // The arrows stay in the list (Reddit: Left took the focus out, onto the screen behind); OK and Back close it.
                .focusProperties {
                    onExit = {
                        if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Left || requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Right ||
                            requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Up || requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Down
                        ) cancelFocusChange()
                    }
                }
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            body(Modifier.heightIn(max = 420.dp))
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit, detail: String? = null) {
    // New look: each choice a card; the one in use tinted with an accent edge (its tick stays).
    FocusSurface(
        onClick = onClick, modifier = modifier.fillMaxWidth(), scale = 1.02f,
        container = if (selected) Tokens.Selected else Tokens.Raised.copy(alpha = 0.6f), edge = if (selected) Tokens.Cyan.copy(alpha = 0.5f) else Tokens.TileEdge,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text(label, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                detail?.let { Text(it, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
            }
            if (selected) Text("✓", style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Bold))
        }
    }
}

/**
 * Unbounded − / + subtitle sync control matching classic media players (VLC, MX Player, Kodi):
 * tap − or + for 100 ms steps, hold to accelerate to 500 ms with no upper/lower cap, and watch
 * the subtitles shift live. Sits at the top of fullscreen video (keeping bottom subtitles clear)
 * or in a bottom sheet on portrait phones (keeping the top video clear).
 */
@Composable
fun SubtitleSyncDialog(
    offsetMs: Int,
    onOffsetChange: (Int) -> Unit,
    toggle: ToggleChoice? = null,
    tag: String = "subtitle_sync_dialog",
    onDismiss: () -> Unit,
) {
    var localOffset by remember { mutableIntStateOf(offsetMs) }
    var dirty by remember { mutableStateOf(false) }
    var lastToggled by remember { mutableStateOf(toggle?.checked) }
    // Load the real saved offset (even if it arrives asynchronously on frame 2) until the user starts nudging,
    // and re-sync when switching scope (channel/title vs global); ignore stale async echoes during rapid taps/holds.
    LaunchedEffect(offsetMs, toggle?.checked) {
        if (toggle?.checked != lastToggled) {
            lastToggled = toggle?.checked
            dirty = false
            localOffset = offsetMs
        } else if (!dirty) {
            localOffset = offsetMs
        }
    }
    val plusFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(plusFocus) }

    val latestOnChange by rememberUpdatedState(onOffsetChange)
    fun nudge(deltaMs: Int) {
        val next = (localOffset + deltaMs).coerceIn(-SUBTITLE_SYNC_LIMIT_MS, SUBTITLE_SYNC_LIMIT_MS)
        dirty = true
        localOffset = next
        latestOnChange(next)
    }
    fun reset() {
        dirty = true
        localOffset = 0
        latestOnChange(0)
        runCatching { plusFocus.requestFocus() }
    }

    val portraitPhone = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT &&
        app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
    val compactLandscape = !portraitPhone && app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV

    val body: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                t("Subtitle sync"),
                modifier = Modifier.weight(1f),
                style = AppTextStyle(color = Tokens.Text, fontSize = if (compactLandscape) Tokens.BodySize else Tokens.HeadingSize, fontWeight = FontWeight.SemiBold),
            )
            if (localOffset != 0) {
                FocusSurface(
                    onClick = ::reset,
                    modifier = Modifier.testTag("${tag}_reset"),
                    container = Tokens.Raised,
                    shape = Tokens.PillShape,
                    scale = 1.03f,
                ) {
                    Text(
                        t("Reset"),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = if (compactLandscape) 0.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SyncStepButton(
                icon = Icons.Rounded.Remove,
                contentDescription = "−100 ms",
                tag = "${tag}_minus",
                compact = compactLandscape,
                onStep = { step -> nudge(-step) },
            )
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    subtitleSyncDeltaLabel(localOffset),
                    modifier = Modifier.testTag("${tag}_value"),
                    textAlign = TextAlign.Center,
                    style = AppTextStyle(color = Tokens.Text, fontSize = if (compactLandscape) 20.sp else 22.sp, fontWeight = FontWeight.Bold),
                )
                Text(
                    if (localOffset == 0) t("In sync") else subtitleSyncLabel(localOffset),
                    textAlign = TextAlign.Center,
                    style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                )
            }
            SyncStepButton(
                icon = Icons.Rounded.Add,
                contentDescription = "+100 ms",
                tag = "${tag}_plus",
                compact = compactLandscape,
                modifier = Modifier.focusRequester(plusFocus),
                onStep = { step -> nudge(step) },
            )
        }
        toggle?.let { tg ->
            var checked by remember(tg.checked) { mutableStateOf(tg.checked) }
            FocusSurface(
                onClick = { checked = !checked; tg.onToggle(checked) },
                modifier = Modifier.fillMaxWidth().testTag("picker_toggle"),
                container = Tokens.Raised,
                scale = 1.02f,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = if (compactLandscape) 8.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tg.label, modifier = Modifier.weight(1f), style = AppTextStyle(color = Tokens.Text, fontSize = if (compactLandscape) Tokens.CaptionSize else Tokens.BodySize))
                    Text(
                        if (checked) t("On") else t("Off"),
                        style = AppTextStyle(color = if (checked) Tokens.Cyan else Tokens.TextSecondary, fontSize = if (compactLandscape) Tokens.CaptionSize else Tokens.BodySize, fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }

    BackHandler(onBack = onDismiss)
    if (portraitPhone) {
        // Portrait phone: video is at the top, so dock the control at the bottom with no dimming over the video. GitHub #210
        // (trmdi): what's under the video is dimmed, as behind the other sheets.
        var ownTop by remember { mutableStateOf(0.dp) }
        val density = androidx.compose.ui.platform.LocalDensity.current
        Box(
            Modifier.fillMaxSize().testTag(tag)
                .onGloballyPositioned { c -> ownTop = with(density) { c.positionOnScreen().y.toDp() } }
                .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxSize().padding(top = app.tiviate.ui.components.sheetTopIn(ownTop)).background(Tokens.ScrimSoft).testTag("${tag}_dim"))
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Tokens.Surface, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .border(1.dp, Tokens.Outline, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .pointerInput(Unit) { detectTapGestures { } }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                body()
            }
        }
        return
    }

    var holdsFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(20) {
            delay(250)
            if (!holdsFocus) runCatching { plusFocus.requestFocus() }
        }
    }
    // Fullscreen (landscape phone, tablet, TV): float compactly at top-center with no scrim so bottom subtitles stay 100% visible.
    Box(
        Modifier.fillMaxSize().testTag(tag)
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .padding(top = if (compactLandscape) 10.dp else Tokens.SafeMargin, start = 16.dp, end = 16.dp)
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .background(Tokens.Scrim, Tokens.Shape)
                .border(1.dp, Tokens.Outline, Tokens.Shape)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 16.dp, vertical = if (compactLandscape) 10.dp else 16.dp)
                .onFocusChanged { holdsFocus = it.hasFocus }
                .focusProperties {
                    onExit = {
                        if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Left || requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Right ||
                            requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Up || requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Down
                        ) cancelFocusChange()
                    }
                }
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(if (compactLandscape) 8.dp else 12.dp),
        ) {
            body()
        }
    }
}

/**
 * Repeatable − / + button: single tap (or OK press) steps 100 ms; holding repeats every 110 ms
 * and accelerates from 100 ms to 500 ms after 1.2 s, working smoothly on both touch and TV remote.
 */
@Composable
private fun SyncStepButton(
    icon: ImageVector,
    contentDescription: String,
    tag: String,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onStep: (Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val latestOnStep by rememberUpdatedState(onStep)
    var touchRepeated by remember { mutableStateOf(false) }
    var keyDown by remember { mutableStateOf(false) }
    var keyDownAt by remember { mutableLongStateOf(0L) }

    FocusSurface(
        onClick = {
            if (touchRepeated) touchRepeated = false else latestOnStep(100)
        },
        modifier = modifier
            .width(if (compact) 64.dp else 72.dp)
            .height(if (compact) 42.dp else 52.dp)
            .testTag(tag)
            .onFocusChanged { if (!it.isFocused) keyDown = false }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touchRepeated = false
                    val downAt = android.os.SystemClock.uptimeMillis()
                    val job = scope.launch {
                        delay(380)
                        touchRepeated = true
                        while (true) {
                            val held = android.os.SystemClock.uptimeMillis() - downAt
                            latestOnStep(subtitleSyncStepMs(held))
                            delay(110)
                        }
                    }
                    waitForUpOrCancellation(pass = PointerEventPass.Initial)
                    job.cancel()
                }
            }
            .onPreviewKeyEvent { e ->
                if (e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                when (e.type) {
                    KeyEventType.KeyDown -> {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (e.nativeKeyEvent.repeatCount == 0) {
                            keyDown = true
                            keyDownAt = now
                            latestOnStep(100)
                        } else if (keyDown) {
                            latestOnStep(subtitleSyncStepMs(now - keyDownAt))
                        }
                        true
                    }
                    KeyEventType.KeyUp -> {
                        keyDown = false
                        true
                    }
                    else -> false
                }
            },
        container = Tokens.Raised,
        shape = Tokens.SmallShape,
        scale = 1.04f,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = contentDescription, tint = Tokens.Text, modifier = Modifier.size(26.dp))
        }
    }
}

/** Live numbers about the stream, top left; refreshed once a second while shown. */
@Composable
fun StatsOverlay(engine: PlaybackEngine) {
    var stats by remember { mutableStateOf(engine.stats()) }
    LaunchedEffect(engine) {
        while (true) {
            delay(1_000)
            stats = engine.stats()
        }
    }
    Box(Modifier.fillMaxSize().padding(Tokens.SafeMargin), contentAlignment = Alignment.TopStart) {
        Column(Modifier.background(Tokens.Scrim, Tokens.Shape).padding(16.dp).testTag("stats_overlay"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            statsLines(stats).forEach { (k, v) ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(k, modifier = Modifier.width(120.dp), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    Text(v, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
                }
            }
        }
    }
}

fun statsLines(s: PlaybackStats): List<Pair<String, String>> = buildList {
    add(t("Video") to listOfNotNull(
        s.videoCodec,
        "${s.width} × ${s.height}".takeIf { s.width > 0 },
        s.frameRate?.let { "%.2f fps".format(it) },
        s.videoBitrate?.let { "%.1f Mbps".format(it / 1_000_000f) },
    ).joinToString(" · ").ifEmpty { "—" })
    add(t("Audio") to listOfNotNull(
        s.audioCodec,
        when (s.audioChannels) { 0 -> null; 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${s.audioChannels} ch" },
        s.sampleRate.takeIf { it > 0 }?.let { "${it / 1000} kHz" },
    ).joinToString(" · ").ifEmpty { "—" })
    s.hdr?.let { add(t("HDR") to it) }
    s.engine?.let { add(t("Player") to listOfNotNull(it, s.decoder).joinToString(" · ")) }
    add(t("Buffer") to "%.1f s".format(s.bufferedMs / 1000f))
    add(t("Dropped") to "${s.droppedFrames} frames")
    add(t("Connection") to if (s.bandwidthKbps > 0) "%.1f Mbps".format(s.bandwidthKbps / 1000f) else "—")
}

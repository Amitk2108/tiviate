package app.tiviate.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.player.PlaybackEngine
import app.tiviate.player.SeekInfo
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import android.os.SystemClock

private const val STEP_MS = 10_000L

/** Whether [SeekBar] shows for what [engine] plays now (it asks twice a second, as the bar does). */
@Composable
fun rememberSeekShown(engine: PlaybackEngine): Boolean {
    var shown by remember { mutableStateOf(engine.seekInfo() != null) }
    LaunchedEffect(engine) {
        while (true) { shown = engine.seekInfo() != null; delay(500) }
    }
    return shown
}

/**
 * Seek bar for streams that can be moved through (films, live channels with a rewind window). Shows
 * nothing for ordinary live channels. Touch: tap or drag the line, or the 10-second buttons. TV: with the
 * line focused, Left/Right move 10 seconds. [interactive] false only shows where playback is.
 * [span]: the archived programme (start, stop in epoch ms) being watched: the bar then reads as clock
 * times, so it covers the whole programme the guide announced, not just the part the server served.
 * [onLive]: back to the channel live from an archived programme (a "Live" button on touch screens).
 */
@Composable
fun SeekBar(
    engine: PlaybackEngine,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    onUse: () -> Unit = {},
    span: Pair<Long, Long>? = null,
    onLive: (() -> Unit)? = null,
    /** The channel's place in the guide: live TV's rewind window then shows where each programme begins. */
    epgRef: String? = null,
) {
    var info by remember { mutableStateOf(engine.seekInfo()) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(engine) {
        while (true) { info = engine.seekInfo(); delay(500) }
    }
    val i = info ?: return
    val haptics = LocalHapticFeedback.current
    val tv = LocalFormFactor.current == FormFactor.TV
    // An archived programme: the bar measures the programme the guide announced, not the (sometimes
    // shorter, sometimes still growing) window the server chose to serve for it.
    val total = span?.let { (it.second - it.first).coerceAtLeast(1L) } ?: i.durationMs
    fun jump(deltaMs: Long) {
        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
        onUse()
        engine.seekBy(deltaMs)
        info = engine.seekInfo()
    }
    fun seekTo(fraction: Float) {
        onUse()
        engine.seekTo((fraction.coerceIn(0f, 1f) * total).toLong())
        info = engine.seekInfo()
    }
    // Holding Left/Right on the remote: the arrows repeat on their own and the step grows with how long
    // the key is held, so a long hold sweeps the programme instead of inching 10 seconds at a time.
    val scope = rememberCoroutineScope()
    var holding by remember { mutableStateOf<Job?>(null) }
    var heldSince by remember { mutableLongStateOf(0L) }
    fun startHold(direction: Int) {
        jump(direction * STEP_MS)
        heldSince = SystemClock.elapsedRealtime()
        holding?.cancel()
        holding = scope.launch {
            while (true) {
                delay(300)
                jump(direction * seekHoldStepMs(SystemClock.elapsedRealtime() - heldSince))
            }
        }
    }
    fun stopHold() {
        holding?.cancel()
        holding = null
    }
    val fraction = (dragged ?: (i.positionMs.toFloat() / total)).coerceIn(0f, 1f)
    val draggedMs = dragged?.let { (it * total).toLong() }
    val (left, right) = if (span != null) {
        // An archived programme: wall-clock times at both ends, so 20:00–21:00 is what the bar says.
        clockOfDay(span.first + (draggedMs ?: i.positionMs)) to clockOfDay(span.second)
    } else {
        seekLabels(i, draggedMs, nowMs = System.currentTimeMillis())
    }
    val label = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium)

    val channels = LocalGraph.current.channels
    val ref = epgRef.takeIf { span == null && i.live }
    val windowMs by rememberUpdatedState(i.durationMs)
    // Of this channel only: after a zap the marks of the one before don't stay.
    var aired by remember(ref) { mutableStateOf(emptyList<ProgrammeEntity>()) }
    if (ref != null) LaunchedEffect(ref) {
        while (true) {
            val now = System.currentTimeMillis()
            aired = channels.programmesBetween(ref, now - windowMs, now)
            delay(30_000)
        }
    }
    val segments = seekSegments(aired, i.durationMs, System.currentTimeMillis())
    // A finger drag only seeks on release: the programme under the thumb is named meanwhile.
    val look = (fraction + SLACK_MS.toFloat() / i.durationMs.coerceAtLeast(1)).coerceAtMost(1f)
    segments.lastOrNull { dragged != null && look >= it.from }?.takeIf { look <= it.to }?.let {
        Text(
            "${formatTime(it.programme.startMs)} – ${formatTime(it.programme.stopMs)}  ${it.programme.title}",
            style = label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("seek_programme"),
        )
    }

    Row(modifier.fillMaxWidth().testTag("seek_bar"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (interactive && !tv) SeekButton(Icons.Rounded.Replay10, t("Back 10 seconds"), "seek_back") { jump(-STEP_MS) }
        Text(left, style = label)
        val interaction = remember { MutableInteractionSource() }
        val focused by interaction.collectIsFocusedAsState()
        BoxWithConstraints(
            Modifier.weight(1f).height(36.dp)
                .then(
                    when {
                        !interactive -> Modifier
                        tv -> Modifier
                            .onKeyEvent { e ->
                                // KeyUp matters here: it is what ends a held arrow's stepping.
                                when (e.key) {
                                    Key.DirectionLeft -> when (e.type) {
                                        KeyEventType.KeyDown -> if (e.nativeKeyEvent.repeatCount == 0) { startHold(-1); true } else true
                                        KeyEventType.KeyUp -> { stopHold(); true }
                                        else -> true
                                    }
                                    Key.DirectionRight -> when (e.type) {
                                        KeyEventType.KeyDown -> if (e.nativeKeyEvent.repeatCount == 0) { startHold(1); true } else true
                                        KeyEventType.KeyUp -> { stopHold(); true }
                                        else -> true
                                    }
                                    // Up/Down leave the line (they go back to changing channel).
                                    Key.DirectionUp, Key.DirectionDown -> {
                                        if (e.type == KeyEventType.KeyDown) { stopHold(); false } else false
                                    }
                                    else -> false
                                }
                            }
                            .focusable(interactionSource = interaction)
                        else -> Modifier
                            .pointerInput(i.durationMs) { detectTapGestures { seekTo(it.x / size.width) } }
                            .pointerInput(i.durationMs) {
                                detectHorizontalDragGestures(
                                    onDragStart = { dragged = (it.x / size.width).coerceIn(0f, 1f); onUse() },
                                    onDragEnd = { dragged?.let(::seekTo); dragged = null },
                                    onDragCancel = { dragged = null },
                                ) { change, _ ->
                                    change.consume()
                                    dragged = (change.position.x / size.width).coerceIn(0f, 1f)
                                    onUse()
                                }
                            }
                    },
                )
                .then(if (focused) Modifier.border(2.dp, Tokens.Selector, Tokens.SmallShape) else Modifier)
                .padding(horizontal = 8.dp)
                .testTag("seek_line"),
            contentAlignment = Alignment.CenterStart,
        ) {
            ProgressLine(fraction.coerceIn(0f, 1f), height = 4.dp)
            // Where one programme ends and the next begins.
            segments.flatMap { listOf(it.from, it.to) }.distinct().filter { it > 0f && it < 1f }.forEach {
                Box(Modifier.offset(x = maxWidth * it - 1.dp).size(width = 2.dp, height = 14.dp).background(Tokens.Text))
            }
            val thumb = if (dragged != null || focused) 18.dp else 14.dp
            Box(Modifier.offset(x = (maxWidth - thumb) * fraction.coerceIn(0f, 1f)).size(thumb).background(Tokens.Cyan, CircleShape))
        }
        // Live: a tap on "Live" goes back to the live edge; behind it, "Live" is a button (Sofiane: a Go to Live button).
        if (interactive && !tv && span == null && behindLive(i, archive = false)) {
            LiveButton(label) { seekTo(1f) }
        } else {
            Text(
                right, style = label,
                modifier = if (i.live && interactive && !tv) Modifier.testTag("seek_live").pointerInput(Unit) { detectTapGestures { seekTo(1f) } } else Modifier,
            )
        }
        if (interactive && !tv) SeekButton(Icons.Rounded.Forward10, t("Forward 10 seconds"), "seek_forward") { jump(STEP_MS) }
        if (interactive && !tv && span != null && onLive != null) LiveButton(label) { onUse(); onLive() }
    }
}

/** A programme's place on the rewind window's line, 0..1. */
internal data class SeekSegment(val programme: ProgrammeEntity, val from: Float, val to: Float)

internal fun seekSegments(programmes: List<ProgrammeEntity>, windowMs: Long, nowMs: Long): List<SeekSegment> {
    if (windowMs <= 0) return emptyList()
    val start = nowMs - windowMs
    fun place(ms: Long) = ((ms - start).toFloat() / windowMs).coerceIn(0f, 1f)
    return programmes.filter { it.stopMs > start && it.startMs < nowMs }.sortedBy { it.startMs }
        .map { SeekSegment(it, place(it.startMs), place(it.stopMs)) }
}

/** Behind the live picture: live TV the viewer paused or rewound, or a programme from the archive ([archive]). */
internal fun behindLive(info: SeekInfo?, archive: Boolean): Boolean = archive || (info != null && info.live && info.rewound)

@Composable
private fun LiveButton(style: TextStyle, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, container = Tokens.Scrim, shape = Tokens.PillShape, scale = 1f, modifier = Modifier.testTag("seek_go_live")) {
        Text(t("Live"), modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = style.copy(color = Tokens.Live, fontWeight = FontWeight.SemiBold))
    }
}

@Composable
private fun SeekButton(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, container = Tokens.Scrim, shape = Tokens.PillShape, scale = 1f, modifier = Modifier.testTag(tag)) {
        Icon(icon, contentDescription = label, tint = Tokens.Text, modifier = Modifier.padding(8.dp).size(26.dp))
    }
}

/**
 * The times beside the bar. Films: played and total. Live with a rewind window: how far behind live
 * (empty at the live edge) and "Live". [draggedMs] shows the drag target instead of the playing place.
 * With [nowMs], the time of day of that place follows how far behind it is.
 */
internal fun seekLabels(info: SeekInfo, draggedMs: Long? = null, nowMs: Long? = null): Pair<String, String> {
    val at = draggedMs ?: info.positionMs
    if (!info.live) return clock(at) to clock(info.durationMs)
    val behind = info.durationMs - at
    val time = nowMs?.let { " · " + clockOfDay(it - behind) }.orEmpty()
    return (if (behind < 10_000) "" else "−" + clock(behind) + time) to t("Live")
}

internal fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    val h = s / 3600
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, s % 3600 / 60, s % 60)
    else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

/** An epoch time as the clock reads it to the second (20:05:30), for an archived programme's ends. */
internal fun clockOfDay(epochMs: Long): String {
    // java.util, not java.time: Android 7 boxes have no java.time (GitHub #55).
    val t = java.util.Calendar.getInstance().apply { timeInMillis = epochMs }
    return String.format(Locale.ROOT, "%02d:%02d:%02d", t.get(java.util.Calendar.HOUR_OF_DAY), t.get(java.util.Calendar.MINUTE), t.get(java.util.Calendar.SECOND))
}

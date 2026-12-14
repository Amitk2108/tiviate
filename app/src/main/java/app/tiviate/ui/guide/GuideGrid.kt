package app.tiviate.ui.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.GuideHighlight
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.t

val GUIDE_ROW_HEIGHT = 58.dp

/**
 * A row height that fills [available] with whole rows (discussion #78: 4½ rows showed, the last one cut): one row more
 * than fits at the usual height, each a little lower, as long as a row stays at least 48 dp.
 */
fun wholeRowHeight(available: Dp, usual: Dp = GUIDE_ROW_HEIGHT, smallest: Dp = 48.dp): Dp {
    if (available <= 0.dp) return usual
    var rows = kotlin.math.ceil(available / usual - 0.001f).toInt().coerceAtLeast(1) // an exact fit isn't one row more
    if (available / rows < smallest) rows = (rows - 1).coerceAtLeast(1)
    return available / rows
}
val GUIDE_CHANNEL_WIDTH = 250.dp

/** A guide row's usual height for the chosen text size: taller rows for bigger text (discussion #20, Skmlog). */
fun guideRowHeight(fontScale: Float): Dp = GUIDE_ROW_HEIGHT * fontScale.coerceAtLeast(1f)

/** The guide's text scale: its own size if set (Reddit, dberthia), else the app's. */
fun guideScale(s: app.tiviate.data.AppSettings): Float = (s.guideFontSize ?: s.fontSize).scale

/** Settings → TV guide font size: the app's size, then Small … Largest, then the app's again. */
fun nextGuideFontSize(current: app.tiviate.data.FontSize?): app.tiviate.data.FontSize? =
    if (current == null) app.tiviate.data.FontSize.entries.first() else app.tiviate.data.FontSize.entries.getOrNull(current.ordinal + 1)

/** Draws [content] at the guide's own text size (the app's whole text size is set once, at the root). */
@Composable
fun GuideTextSize(s: app.tiviate.data.AppSettings, content: @Composable () -> Unit) {
    val own = s.guideFontSize
    val d = androidx.compose.ui.platform.LocalDensity.current
    val density = if (own == null || own == s.fontSize) d else androidx.compose.ui.unit.Density(d.density, d.fontScale / s.fontSize.scale * own.scale)
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density, content = content)
}

/** Time ruler over the programme columns: one label per slot. */
@Composable
fun GuideHeader(viewStartMs: Long, windowMs: Long, slotMs: Long, stripWidth: Dp, dayLabel: String, channelWidth: Dp = GUIDE_CHANNEL_WIDTH, slide: (() -> Float)? = null) {
    Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(dayLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(channelWidth).padding(start = if (channelWidth < 120.dp) 4.dp else 16.dp), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
        Box(Modifier.width(stripWidth).fillMaxHeight().clipToBounds().slide(slide)) {
            // The phone guide stops anywhere (20:02): its labels stay on the half hours; one partly scrolled away is left out.
            var t = if (slide == null) viewStartMs else viewStartMs + Math.floorMod(-(viewStartMs + java.util.TimeZone.getDefault().getOffset(viewStartMs)), slotMs)
            while (t < viewStartMs + windowMs) {
                val x = stripWidth * ((t - viewStartMs).toFloat() / windowMs)
                Text(formatTime(t), modifier = Modifier.offset(x = x + 8.dp).align(Alignment.CenterStart), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
                t += slotMs
            }
        }
    }
}

/**
 * One guide row: channel cell plus the programmes intersecting the visible window. Only the focused
 * row receives a non-null [focused] block, so moving left/right recomposes a single row.
 */
@Composable
fun GuideRow(
    channel: ChannelEntity?,
    programmes: List<ProgrammeEntity>,
    viewStartMs: Long,
    windowMs: Long,
    nowMs: Long,
    stripWidth: Dp,
    isPlaying: Boolean,
    showNumber: Boolean,
    focused: FocusBlock?,
    highlight: GuideHighlight = GuideHighlight.ON_AIR,
    emptyBlocks: List<FocusBlock> = emptyList(),
    channelWidth: Dp = GUIDE_CHANNEL_WIDTH,
    /** Programmes with a reminder ([app.tiviate.data.Reminders.key]): a bell before the title. */
    reminders: Set<String> = emptySet(),
    /** Settings → Playback → Try catch-up even when the playlist says nothing about it (PR #39). */
    guessCatchup: Boolean = false,
    /** The row's place in a group that counts from 1 (discussion #56); null shows the channel's own number. */
    number: Int? = null,
    /** The TV guide fits whole rows on screen ([wholeRowHeight]); the phone guide keeps the usual height. */
    rowHeight: Dp = GUIDE_ROW_HEIGHT,
    /** The phone guide: each programme's start time under its title (GitHub #89). */
    showTimes: Boolean = false,
    /** The phone guide: pixels dragged short of a [SLIDE_STEP_MS] step, drawn as a slide without recomposing the row. */
    slide: (() -> Float)? = null,
) {
    Row(
        Modifier.fillMaxWidth().height(rowHeight).padding(vertical = 2.dp)
            // The selected row: one big yellow frame around the channel and its programmes (drawn over them).
            .then(if (focused != null) Modifier.border(3.dp, Tokens.Selector, Tokens.SmallShape).testTag("guide_selected_row") else Modifier),
    ) {
        ChannelCell(channel, isPlaying, showNumber, rowFocused = focused != null, width = channelWidth, number = number)
        Box(Modifier.width(stripWidth).fillMaxHeight().clipToBounds().slide(slide)) {
            val viewEnd = viewStartMs + windowMs
            val edge = if (slide == null) 0L else SLIDE_STEP_MS // sliding brings up to a step either side into view
            val type = channel?.let { app.tiviate.core.catchup.Catchup.effectiveType(it.catchupType, it.catchupSource, guessCatchup) }
            val archive = channel != null && (type != null || !channel.catchupSource.isNullOrBlank())
            fun replay(startMs: Long, stopMs: Long) =
                archive && app.tiviate.core.catchup.Catchup.available(type, channel!!.catchupSource, channel.catchupDays, startMs, stopMs, nowMs)
            for (p in programmes) {
                if (p.stopMs <= viewStartMs - edge || p.startMs >= viewEnd + edge) continue
                val isFocused = focused?.programme?.id == p.id && focused.programme != null
                val reminded = channel != null && reminders.isNotEmpty() && app.tiviate.data.Reminders.key(channel.playlistId, channel.stableKey, p.startMs) in reminders
                ProgrammeBlock(p.title, p.startMs, p.stopMs, viewStartMs, windowMs, stripWidth, nowMs, isFocused, highlight = highlight, replay = replay(p.startMs, p.stopMs), reminded = reminded, showTime = showTimes)
            }
            // Nothing scheduled: "No information" blocks, so the row never ends in a gap.
            for (e in emptyBlocks) {
                if (focused != null && focused.programme == null && focused.startMs == e.startMs) continue
                ProgrammeBlock(t("No information"), e.startMs, e.stopMs, viewStartMs, windowMs, stripWidth, nowMs, focused = false, empty = true, replay = replay(e.startMs, e.stopMs))
            }
            if (focused != null && focused.programme == null && focused.stopMs > viewStartMs && focused.startMs < viewEnd) {
                ProgrammeBlock(
                    t("No information"), focused.startMs, focused.stopMs, viewStartMs, windowMs, stripWidth, nowMs, focused = true, empty = true,
                    replay = replay(focused.startMs, focused.stopMs),
                )
            }
        }
    }
}

@Composable
private fun ChannelCell(channel: ChannelEntity?, isPlaying: Boolean, showNumber: Boolean, rowFocused: Boolean, width: Dp = GUIDE_CHANNEL_WIDTH, number: Int? = null) {
    val logoOnly = width < 120.dp // phones: a narrow column with just the logo
    Row(
        Modifier
            .width(width)
            .fillMaxHeight()
            .padding(end = 4.dp)
            .background(if (rowFocused) Tokens.Raised else Tokens.Surface, Tokens.SmallShape)
            // The playing channel: a light green outline (the selected row gets the yellow frame instead).
            .then(if (isPlaying && !rowFocused) Modifier.border(1.5.dp, Tokens.LiveSoft, Tokens.SmallShape) else Modifier)
            .padding(horizontal = if (logoOnly) 6.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (logoOnly) Arrangement.Center else Arrangement.spacedBy(10.dp),
    ) {
        if (channel == null) return@Row
        if (logoOnly) { ChannelLogo(channel, 40.dp); return@Row }
        if (showNumber) Text("${number ?: channel.number}", modifier = Modifier.width(34.dp), style = TextStyle(color = if (isPlaying) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
        ChannelLogo(channel, 40.dp)
        Text(
            channel.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = when { rowFocused -> Tokens.Selector; isPlaying -> Tokens.Cyan; else -> Tokens.Text },
                fontSize = Tokens.CaptionSize,
                fontWeight = if (rowFocused) FontWeight.SemiBold else FontWeight.Medium,
            ),
        )
        app.tiviate.ui.player.ArchiveMark(channel)
        if (isPlaying) Text("▶", style = TextStyle(color = Tokens.Live, fontSize = Tokens.CaptionSize)) // playing now
    }
}

/** A programme tile in the strip, as parts of the strip's width: where it starts (before 0 when it began earlier),
 *  its whole length, the part scrolled away on the left, and the part in view. */
internal data class BlockPlace(val start: Float, val width: Float, val hidden: Float, val visible: Float)

/**
 * GitHub #89: the tile is laid out at its whole length and only moved while the guide scrolls, so its title isn't
 * measured and shortened again on every frame; the title moves along the part scrolled away, staying in view.
 */
internal fun blockPlace(startMs: Long, stopMs: Long, viewStartMs: Long, windowMs: Long): BlockPlace {
    val from = maxOf(startMs, viewStartMs)
    val to = minOf(stopMs, viewStartMs + windowMs)
    val w = windowMs.toFloat()
    return BlockPlace((startMs - viewStartMs) / w, (stopMs - startMs) / w, (from - startMs) / w, (to - from).coerceAtLeast(0) / w)
}

/** A sliver narrower than this shows no title: a lone "…" says nothing (GitHub #89). */
internal fun showsTitle(visibleDp: Float): Boolean = visibleDp >= 36f

@Composable
private fun ProgrammeBlock(
    title: String,
    startMs: Long,
    stopMs: Long,
    viewStartMs: Long,
    windowMs: Long,
    stripWidth: Dp,
    nowMs: Long,
    focused: Boolean,
    empty: Boolean = false,
    highlight: GuideHighlight = GuideHighlight.ON_AIR,
    /** Already aired and in the channel's archive: OK plays it (catch-up). */
    replay: Boolean = false,
    reminded: Boolean = false,
    showTime: Boolean = false,
) {
    val place = blockPlace(startMs, stopMs, viewStartMs, windowMs)
    val hidden = stripWidth * place.hidden
    val past = stopMs <= nowMs
    val live = startMs <= nowMs && nowMs < stopMs
    val bg = when {
        focused -> Tokens.Raised
        live && highlight == GuideHighlight.ON_AIR -> Color(0xFF0F1A2E)
        else -> Tokens.Surface
    }
    // "Progress only": the elapsed part of the programme on air is shaded instead.
    val elapsed = if (live && !focused && highlight == GuideHighlight.PROGRESS) {
        ((nowMs - startMs).toFloat() / (stopMs - startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
    } else {
        0f
    }
    Box(
        Modifier
            .offset(x = stripWidth * place.start)
            // GitHub #98: wider than the strip (a long programme), its width was cut to the strip's and the row ended early.
            .wrapContentWidth(Alignment.Start, unbounded = true)
            .width(stripWidth * place.width)
            .fillMaxHeight()
            .padding(end = 3.dp)
            .clip(Tokens.SmallShape)
            .background(bg)
            .drawBehind { if (elapsed > 0f) drawRect(ELAPSED, size = size.copy(width = size.width * elapsed)) }
            .then(if (focused) Modifier.border(1.dp, Tokens.Selector.copy(alpha = 0.45f), Tokens.SmallShape).testTag("guide_focused") else Modifier)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (showsTitle((stripWidth * place.visible).value)) Column(Modifier.offset(x = hidden)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
        if (replay || reminded) {
            androidx.tv.material3.Icon(
                if (replay) androidx.compose.material.icons.Icons.Rounded.History else androidx.compose.material.icons.Icons.Rounded.Notifications,
                contentDescription = if (replay) t("Catch-up") else t("Reminder set"),
                tint = Tokens.Cyan, modifier = Modifier.padding(end = 6.dp).size(14.dp),
            )
        }
        Text(
            title,
            maxLines = if (app.tiviate.ui.theme.ThemeState.twoLineTitles) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = when {
                    empty -> Tokens.TextSecondary
                    past && !focused -> Tokens.TextSecondary.copy(alpha = 0.7f)
                    else -> Tokens.Text
                },
                fontSize = Tokens.CaptionSize,
                fontWeight = if (focused || live) FontWeight.SemiBold else FontWeight.Normal,
            ),
        )
        }
        // GitHub #89: when titles take one line, the second shows when the programme starts.
        if (showTime && !empty && !app.tiviate.ui.theme.ThemeState.twoLineTitles) {
            Text(formatTime(startMs), maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        }
        }
    }
}

/** Vertical line marking the current time across the programme columns. */
@Composable
fun NowLine(viewStartMs: Long, windowMs: Long, nowMs: Long, stripWidth: Dp, channelWidth: Dp = GUIDE_CHANNEL_WIDTH, slide: (() -> Float)? = null) {
    if (nowMs < viewStartMs || nowMs >= viewStartMs + windowMs) return
    val x = channelWidth + stripWidth * ((nowMs - viewStartMs).toFloat() / windowMs)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.offset(x = x).slide(slide).width(2.dp).fillMaxHeight().background(Tokens.Cyan))
    }
}

private val ELAPSED = Color(0xFF16263D)

/** The phone guide moves its rows in steps this long; drags in between only slide them ([GuideState.drag]). */
internal const val SLIDE_STEP_MS = 2 * 60_000L

private fun Modifier.slide(by: (() -> Float)?): Modifier = if (by == null) this else graphicsLayer { translationX = by() }

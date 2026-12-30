package app.tiviate.ui.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.R
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.t

/**
 * The "Classic cable box" guide style (Settings → Appearance → Guide style): a near-black screen edge to edge, slate
 * cells, blue only on what is selected. Its colours, sizes and drawing live here; the guide reads [LocalCableGuide] to
 * choose between this and the usual look. TV only: the phone guide never provides it.
 */
val LocalCableGuide = staticCompositionLocalOf { false }

internal object CableStyle {
    /** Behind the details at the top. */
    val Background = Color(0xFF101A2C)
    /** Behind the times, the channels and the bar at the bottom. */
    val Column = Color(0xFF05080F)
    val Cell = Color(0xFF3D5378)
    val QuietCell = Color(0xFF2B3A54)
    val Highlight = Color(0xFF1F5BFF)
    val Divider = Color(0xFF44546F)
    val Text = Color.White
    val QuietText = Color(0xFFC9D3E3)
    val Label = Color(0xFF8FC4FF)

    val Family = FontFamily(
        Font(R.font.source_sans_3_regular, FontWeight.Normal),
        Font(R.font.source_sans_3_medium, FontWeight.Medium),
        Font(R.font.source_sans_3_semibold, FontWeight.SemiBold),
    )

    // A TV is 960 × 540 dp: half the pixel sizes of the 1080p design. Under the usual preview seven rows fit exactly.
    val ChannelWidth = 190.dp
    val RowHeight = 36.dp
    val SmallestRow = 32.dp
    val TopHeight = 225.dp
    val SmallTopHeight = 153.dp
    val HeaderHeight = 31.dp
    val FooterHeight = 32.dp
    val PreviewWidth = 350.dp
    val SmallPreviewWidth = 222.dp
    /** Text keeps this far from the edge of the screen; the colours reach the edge. */
    val EdgeMargin = 30.dp
    val Gap = 1.5.dp

    fun text(size: Int, weight: FontWeight = FontWeight.Normal, color: Color = Text) =
        TextStyle(color = color, fontSize = size.sp, fontWeight = weight, fontFamily = Family)

    /** For the bars of a fixed height (times, preview, bottom): bigger guide text grows them only as far as they have room. */
    @Composable
    fun barText(size: Int, weight: FontWeight = FontWeight.Normal): TextStyle {
        val scale = LocalDensity.current.fontScale
        return text(size, weight).copy(fontSize = (size * scale.coerceAtMost(1.15f) / scale).sp)
    }
}

/** About how wide a name is, in dp, at the row's 16 sp text; a little over, so that a name which seems to fit does. */
private fun nameWidth(name: String, fontScale: Float): Float =
    fontScale * name.sumOf { if (it.code >= 0x2E80) 16.0 else if (it.isUpperCase()) 10.0 else 7.6 }.toFloat()

/** Name and number, a heart on favourites; the selected row's channel has a blue frame. */
@Composable
internal fun CableChannelCell(channel: ChannelEntity?, isPlaying: Boolean, showNumber: Boolean, favorite: Boolean, width: Dp, number: Int?, selected: Boolean) {
    Row(
        Modifier.width(width).fillMaxHeight().background(CableStyle.Column)
            .padding(start = CableStyle.EdgeMargin - 8.dp, end = 2.dp, top = CableStyle.Gap, bottom = CableStyle.Gap)
            .then(if (selected) Modifier.border(2.dp, CableStyle.Highlight).testTag("guide_selected_channel") else Modifier)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (channel == null) return@Row
        val scale = LocalDensity.current.fontScale
        val archive = app.tiviate.core.catchup.Catchup.supported(channel.catchupType, channel.catchupSource)
        // What the marks and the number leave (each with its gap of 6): a name that needs more takes two smaller lines.
        val marks = (if (archive) 22 else 0) + (if (isPlaying) 22 else 0) + (if (favorite) 20 else 0)
        val digits = if (showNumber) 6 + 8.5f * scale * "${number ?: channel.number}".length else 0f
        val long = nameWidth(channel.name, scale) > width.value - CableStyle.EdgeMargin.value - 10 - marks - digits
        Text(
            channel.name, modifier = Modifier.weight(1f), maxLines = if (long) 2 else 1, overflow = TextOverflow.Ellipsis,
            style = if (long) CableStyle.text(12).copy(lineHeight = 13.sp) else CableStyle.text(16),
        )
        app.tiviate.ui.player.ArchiveMark(channel)
        if (isPlaying) PlayingBars()
        if (favorite) Icon(Icons.Rounded.FavoriteBorder, contentDescription = t("Favorite"), tint = CableStyle.Text, modifier = Modifier.size(14.dp).testTag("guide_favorite"))
        if (showNumber) Text("${number ?: channel.number}", maxLines = 1, softWrap = false, style = CableStyle.text(16))
    }
}

/** One programme: a flat cell with its title; the highlighted one turns bright blue. */
@Composable
internal fun CableProgrammeBlock(
    title: String,
    startMs: Long,
    stopMs: Long,
    viewStartMs: Long,
    windowMs: Long,
    stripWidth: Dp,
    focused: Boolean,
    empty: Boolean,
    replay: Boolean,
    reminded: Boolean,
    recorded: Boolean,
    genre: Color?,
    slide: (() -> Float)?,
) {
    val place = blockPlace(startMs, stopMs, viewStartMs, windowMs)
    val shown = stripWidth * place.visible
    fun androidx.compose.ui.unit.Density.edgePx(): Float = (-(slide?.invoke() ?: 0f) - (stripWidth * place.start).toPx()).coerceAtLeast(0f)
    Box(
        Modifier
            .offset(x = stripWidth * place.start)
            .wrapContentWidth(Alignment.Start, unbounded = true)
            .width(stripWidth * place.width)
            .fillMaxHeight()
            .padding(end = CableStyle.Gap, bottom = CableStyle.Gap)
            .background(if (focused) CableStyle.Highlight else if (empty) CableStyle.QuietCell else CableStyle.Cell)
            .drawBehind {
                if (showsTitle(shown.value)) genre?.let { drawRect(it, topLeft = Offset(edgePx(), 0f), size = Size(3.dp.toPx(), size.height)) }
            }
            .then(if (focused) Modifier.testTag("guide_focused") else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (!showsTitle(shown.value)) return@Box
        // As wide as the part in view, so a long title ends in "…" there.
        Row(
            Modifier.offset { IntOffset(edgePx().toInt(), 0) }.padding(start = 11.dp).widthIn(max = (shown - 13.dp).coerceAtLeast(0.dp)).clipToBounds(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (recorded && !empty) Icon(Icons.Rounded.FiberManualRecord, contentDescription = t("Recording scheduled"), tint = Color(0xFFFF5A6E), modifier = Modifier.size(12.dp).testTag("programme_recording"))
            if (replay || reminded) {
                Icon(
                    if (replay) Icons.Rounded.History else Icons.Rounded.Notifications,
                    contentDescription = if (replay) t("Catch-up") else t("Reminder set"), tint = CableStyle.Label, modifier = Modifier.size(14.dp),
                )
            }
            Text(title, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, style = CableStyle.text(16, color = if (empty && !focused) CableStyle.QuietText else CableStyle.Text))
        }
    }
}

/** The strip of a channel with no guide. */
@Composable
internal fun CableNoGuideRow(focused: Boolean, text: String) {
    Box(
        Modifier.fillMaxSize().padding(end = CableStyle.Gap, bottom = CableStyle.Gap).background(if (focused) CableStyle.Highlight else CableStyle.QuietCell).padding(horizontal = 11.dp)
            .then(if (focused) Modifier.testTag("guide_focused") else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = CableStyle.text(15, color = if (focused) CableStyle.Text else CableStyle.QuietText))
    }
}

/** "Tue, 12/29", in the order the viewer's language writes it. */
private fun shortDate(ms: Long): String {
    val locale = java.util.Locale.getDefault()
    return java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEMd"), locale).format(java.util.Date(ms))
}

/** The time row: the date over the channels, then the half hours, each with a line before it. */
@Composable
internal fun CableGuideHeader(viewStartMs: Long, windowMs: Long, slotMs: Long, stripWidth: Dp, channelWidth: Dp) {
    val first = viewStartMs + Math.floorMod(-(viewStartMs + java.util.TimeZone.getDefault().getOffset(viewStartMs)), slotMs)
    val slots = generateSequence(first) { it + slotMs }.takeWhile { it < viewStartMs + windowMs }.toList()
    val slotWidth = stripWidth * (slotMs.toFloat() / windowMs)
    Row(Modifier.fillMaxWidth().height(CableStyle.HeaderHeight).testTag("guide_cable_header"), verticalAlignment = Alignment.CenterVertically) {
        Text(
            shortDate(viewStartMs), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(channelWidth).padding(start = CableStyle.EdgeMargin, end = 8.dp), style = CableStyle.barText(15),
        )
        Box(Modifier.width(stripWidth).fillMaxHeight().clipToBounds()) {
            for (slot in slots) {
                val x = stripWidth * ((slot - viewStartMs).toFloat() / windowMs)
                Box(Modifier.offset(x = x).width(slotWidth).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                    if (slot > viewStartMs) Box(Modifier.width(1.dp).fillMaxHeight().background(CableStyle.Divider))
                    Text(formatTime(slot), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 11.dp), style = CableStyle.barText(15))
                }
            }
        }
    }
}

/**
 * Above the grid: the highlighted channel and show, and the live preview in the corner. The preview goes on with the
 * playing channel while the highlight moves, so a bar under it says which channel that is, and the time.
 */
@Composable
internal fun CableGuideTop(
    block: FocusBlock?,
    channel: ChannelEntity?,
    number: Int?,
    playing: ChannelEntity?,
    showNumber: Boolean,
    nowMs: Long,
    small: Boolean,
    preview: (@Composable (Modifier) -> Unit)?,
) {
    val programme: ProgrammeEntity? = block?.programme
    Row(Modifier.fillMaxWidth().height(if (small) CableStyle.SmallTopHeight else CableStyle.TopHeight).testTag("guide_cable_top")) {
        Column(Modifier.weight(1f).padding(start = CableStyle.EdgeMargin, end = 24.dp, top = if (small) 10.dp else 18.dp, bottom = 6.dp)) {
            if (channel != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    ChannelLogo(channel, if (small) 34.dp else 46.dp)
                    Column {
                        Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("guide_cable_channel"), style = CableStyle.text(if (small) 16 else 19))
                        if (showNumber && !small) Text("${number ?: channel.number}", maxLines = 1, style = CableStyle.text(17))
                    }
                }
            }
            // A channel with no guide, on now, has no show to name or time (discussion #212); a half hour picked further
            // along does show, as OK there can play it from the archive.
            val onNow = block != null && block.startMs <= nowMs && nowMs < block.stopMs
            val known = programme != null || channel?.epgRef != null
            if (known) {
                Text(
                    programme?.title ?: t("No programme information"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (small) 3.dp else 10.dp), style = CableStyle.text(if (small) 19 else 23, FontWeight.Medium),
                )
            }
            if (block != null && (known || !onNow)) {
                val episode = programme?.episode?.takeIf { it.isNotBlank() }?.let { "    $it" }.orEmpty()
                Text(
                    "${formatTime(block.startMs)} – ${formatTime(block.stopMs)}$episode", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("guide_cable_times"), style = CableStyle.text(if (small) 15 else 17),
                )
            }
            if (programme != null && (programme.isNew || !programme.description.isNullOrBlank())) {
                val new = t("New").uppercase()
                Box(Modifier.padding(top = 2.dp).then(if (programme.isNew) Modifier.testTag("programme_new") else Modifier)) {
                    Text(
                        buildAnnotatedString {
                            if (programme.isNew) withStyle(SpanStyle(color = CableStyle.Label)) { append("$new  ") }
                            append(programme.description.orEmpty())
                        },
                        maxLines = if (small) 2 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("guide_description"), style = CableStyle.text(16),
                    )
                }
            }
        }
        Column(Modifier.width(if (small) CableStyle.SmallPreviewWidth else CableStyle.PreviewWidth).fillMaxHeight()) {
            val window = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
            // With the guide over the video there is no small window: the video shows through here.
            if (preview != null) preview(window) else Box(window)
            Row(
                Modifier.fillMaxWidth().weight(1f).background(CableStyle.Cell).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    playing?.let { if (showNumber) "${it.name} • ${it.number}" else it.name }.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("guide_preview_channel"), style = CableStyle.barText(15),
                )
                Text(formatTime(nowMs), maxLines = 1, softWrap = false, modifier = Modifier.testTag("guide_now_time"), style = CableStyle.barText(15))
            }
        }
    }
}

/** The bar at the bottom: the group being shown and what the remote's buttons do ([hints]: only while the grid has the keys). */
@Composable
internal fun CableGuideFooter(group: String, hints: Boolean, overlay: Boolean) {
    Row(
        Modifier.fillMaxWidth().height(CableStyle.FooterHeight).then(if (overlay) Modifier else Modifier.background(CableStyle.Column))
            .padding(horizontal = CableStyle.EdgeMargin).testTag("guide_cable_footer"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        Text(t("TV guide") + ": " + group, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), style = CableStyle.barText(14))
        if (hints) {
            Hint(t("Menu").uppercase(), t("Options"))
            Hint(t("Info").uppercase(), t("Programme description"))
            Hint("◀", t("Groups"))
        }
    }
}

@Composable
private fun Hint(key: String, what: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            key, maxLines = 1, softWrap = false, style = CableStyle.barText(11, FontWeight.SemiBold),
            modifier = Modifier.background(CableStyle.Highlight, RoundedCornerShape(8.dp)).padding(horizontal = 9.dp, vertical = 2.dp),
        )
        Text(what, maxLines = 1, softWrap = false, style = CableStyle.barText(14))
    }
}

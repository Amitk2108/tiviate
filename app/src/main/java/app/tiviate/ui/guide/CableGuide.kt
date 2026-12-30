package app.tiviate.ui.guide

import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import app.tiviate.ui.components.RemoteImage
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.t

/**
 * The "Classic cable box" guide style (Settings → Appearance → Guide style): flat blue panels, square cells and a
 * solid highlight. Its colours, sizes and drawing live here; the guide reads [LocalCableGuide] to choose between
 * this and the usual look. TV only: the phone guide never provides it.
 */
val LocalCableGuide = staticCompositionLocalOf { false }

private val CLOCK = Regex("""\d{1,2}[:.h]\d{2}""")

/** "11:49 PM" or "PM 11:49" as "11:49": the large clock has no room for AM or PM, wherever a language puts it. */
internal fun clockOnly(time: String): String = CLOCK.find(time)?.value ?: time

internal object CableStyle {
    val Background = Color(0xFF2A46D6)
    val Column = Color(0xFF2655D9)
    val Cell = Color(0xFF183174)
    val Highlight = Color(0xFF3277F9)
    val Divider = Color(0xFF3A55B0)
    val NowMarker = Color(0xFFE0338A)
    val Text = Color.White
    val Label = Color(0xFF8FC4FF)

    val Family = FontFamily(
        Font(R.font.montserrat_light, FontWeight.Light),
        Font(R.font.montserrat_regular, FontWeight.Normal),
        Font(R.font.montserrat_medium, FontWeight.Medium),
        Font(R.font.montserrat_semibold, FontWeight.SemiBold),
    )

    // A TV is 960 × 540 dp: half the pixel sizes of the 1080p design.
    val ChannelWidth = 220.dp
    val RowHeight = 54.dp
    val TopHeight = 170.dp
    val HeaderHeight = 40.dp
    val EdgeMargin = 45.dp

    fun text(size: Int, weight: FontWeight = FontWeight.Normal, color: Color = Text) =
        AppTextStyle(color = color, fontSize = size.sp, fontWeight = weight, fontFamily = Family)
}

/** A cell's right and bottom divider lines. */
private fun Modifier.dividers(right: Boolean = true): Modifier = drawBehind {
    val w = 1.dp.toPx()
    if (right) drawRect(CableStyle.Divider, topLeft = Offset(size.width - w, 0f), size = Size(w, size.height))
    drawRect(CableStyle.Divider, topLeft = Offset(0f, size.height - w), size = Size(size.width, w))
}

/** Logo, number and name; a heart on favourites. */
@Composable
internal fun CableChannelCell(channel: ChannelEntity?, isPlaying: Boolean, showNumber: Boolean, favorite: Boolean, width: Dp, number: Int?) {
    Row(
        Modifier.width(width).fillMaxHeight().background(CableStyle.Column).dividers(right = false).padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (channel == null) return@Row
        ChannelLogo(channel, 36.dp)
        if (showNumber) Text("${number ?: channel.number}", maxLines = 1, softWrap = false, modifier = Modifier.width(34.dp), style = CableStyle.text(16))
        Text(channel.name, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, style = CableStyle.text(12))
        app.tiviate.ui.player.ArchiveMark(channel)
        if (isPlaying) PlayingBars()
        if (favorite) Icon(Icons.Rounded.FavoriteBorder, contentDescription = t("Favorite"), tint = CableStyle.Text, modifier = Modifier.size(15.dp).testTag("guide_favorite"))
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
    isNew: Boolean,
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
            .background(if (focused) CableStyle.Highlight else CableStyle.Cell)
            .dividers()
            .drawBehind {
                if (showsTitle(shown.value)) genre?.let { drawRect(it, topLeft = Offset(edgePx(), 0f), size = Size(3.dp.toPx(), size.height)) }
            }
            .then(if (focused) Modifier.testTag("guide_focused") else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (!showsTitle(shown.value)) return@Box
        // As wide as the part in view, so a long title is cut off at the edge, as a cable box does.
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
            if (isNew && !empty) Text(t("New").uppercase(), maxLines = 1, style = CableStyle.text(11, FontWeight.Medium, CableStyle.Label), modifier = Modifier.testTag("programme_new"))
            Text(title, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip, style = CableStyle.text(if (empty) 14 else 18))
        }
    }
}

/** The strip of a channel with no guide. */
@Composable
internal fun CableNoGuideRow(focused: Boolean, text: String) {
    Box(
        Modifier.fillMaxSize().background(if (focused) CableStyle.Highlight else CableStyle.Cell).dividers().padding(horizontal = 11.dp)
            .then(if (focused) Modifier.testTag("guide_focused") else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = CableStyle.text(14))
    }
}

/** The time row: the time now in large type with a marker under it, the later half hours small. */
@Composable
internal fun CableGuideHeader(viewStartMs: Long, windowMs: Long, slotMs: Long, stripWidth: Dp, label: String, channelWidth: Dp, nowMs: Long, slide: (() -> Float)?) {
    val first = viewStartMs + Math.floorMod(-(viewStartMs + java.util.TimeZone.getDefault().getOffset(viewStartMs)), slotMs)
    val slots = generateSequence(first) { it + slotMs }.takeWhile { it < viewStartMs + windowMs }.toList()
    val slotWidth = stripWidth * (slotMs.toFloat() / windowMs)
    val nowInView = nowMs >= viewStartMs && nowMs < viewStartMs + windowMs
    // Where the half hour that holds "now" begins.
    val nowSlotX = stripWidth * (((nowMs - Math.floorMod(nowMs + java.util.TimeZone.getDefault().getOffset(nowMs), slotMs) - viewStartMs).toFloat() / windowMs).coerceAtLeast(0f))
    Row(Modifier.fillMaxWidth().height(CableStyle.HeaderHeight)) {
        Box(Modifier.width(channelWidth).fillMaxHeight().padding(start = 7.dp, bottom = 6.dp), contentAlignment = Alignment.BottomStart) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = CableStyle.text(12, FontWeight.Medium, CableStyle.Label))
        }
        Box(Modifier.width(stripWidth).fillMaxHeight().clipToBounds().graphicsLayer { translationX = slide?.invoke() ?: 0f }) {
            for (slot in slots) {
                val x = stripWidth * ((slot - viewStartMs).toFloat() / windowMs)
                val taken = nowInView && x >= nowSlotX - 1.dp && x < nowSlotX + slotWidth - 1.dp
                if (!taken && x + 40.dp < stripWidth) {
                    Box(Modifier.offset(x = x).fillMaxHeight().padding(bottom = 8.dp), contentAlignment = Alignment.BottomStart) {
                        Text(formatTime(slot), maxLines = 1, softWrap = false, style = CableStyle.text(13, FontWeight.Medium))
                    }
                }
            }
            if (nowInView) {
                Column(Modifier.offset(x = nowSlotX).width(slotWidth * 0.76f).fillMaxHeight(), verticalArrangement = Arrangement.Bottom) {
                    // Without AM or PM, as a cable box shows it; the full time didn't fit with the group column open.
                    Text(clockOnly(formatTime(nowMs)), maxLines = 1, softWrap = false, modifier = Modifier.testTag("guide_now_time"), style = CableStyle.text(22, FontWeight.Light))
                    Box(Modifier.padding(top = 2.dp).fillMaxWidth().height(3.dp).background(CableStyle.NowMarker))
                }
            }
        }
    }
}

/** Above the grid: the show's picture, its details and the live preview on the right. */
@Composable
internal fun CableGuideTop(
    block: FocusBlock?,
    channel: ChannelEntity?,
    previewWidth: Dp,
    preview: (@Composable (Modifier) -> Unit)?,
) {
    val programme: ProgrammeEntity? = block?.programme
    Row(
        Modifier.fillMaxWidth().height(CableStyle.TopHeight).padding(start = CableStyle.EdgeMargin, end = CableStyle.EdgeMargin, top = 24.dp).testTag("guide_cable_top"),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Box(Modifier.padding(top = 6.dp).size(80.dp, 115.dp).background(CableStyle.Cell), contentAlignment = Alignment.Center) {
            val picture = programme?.iconUrl
            if (picture != null) RemoteImage(picture, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().testTag("guide_programme_icon"))
            else if (channel != null) ChannelLogo(channel, 56.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            // Discussion #212: channels with no guide linked at all leave out "No programme information".
            if (programme != null || channel?.epgRef != null) Text(programme?.title ?: t("No programme information"), maxLines = 1, overflow = TextOverflow.Ellipsis, style = CableStyle.text(26))
            val times = block?.let { "${formatTime(it.startMs)} – ${formatTime(it.stopMs)}    " }.orEmpty()
            val which = channel?.let { "${it.number} ${it.name}" }.orEmpty()
            val episode = programme?.episode?.takeIf { it.isNotBlank() }?.let { "    $it" }.orEmpty()
            Text(times + which + episode, maxLines = 1, overflow = TextOverflow.Ellipsis, style = CableStyle.text(15))
            programme?.description?.let {
                Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 360.dp).testTag("guide_description"), style = CableStyle.text(15))
            }
        }
        if (preview != null) preview(Modifier.width(previewWidth).aspectRatio(16f / 9f))
    }
}

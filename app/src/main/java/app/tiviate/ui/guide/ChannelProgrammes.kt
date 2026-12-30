package app.tiviate.ui.guide

import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.core.catchup.Catchup
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens

private const val DAY = 86_400_000L
private val ON_AIR = Color(0xFF0F1A2E)

/**
 * [channel]'s programmes, from as far back as its archive (or [pastDays] of guide) reaches to two days ahead.
 * Reloaded every five minutes of [now].
 */
@Composable
fun rememberChannelProgrammes(channel: ChannelEntity?, pastDays: Int, now: Long, guessCatchup: Boolean = false): List<ProgrammeEntity> {
    val graph = LocalGraph.current
    val ref = channel?.epgRef
    val archive = channel != null && Catchup.supported(Catchup.effectiveType(channel.catchupType, channel.catchupSource, guessCatchup), channel.catchupSource)
    val back = maxOf(pastDays, if (archive) channel?.catchupDays?.takeIf { it > 0 } ?: Catchup.DEFAULT_DAYS else 0)
    val list by produceState(emptyList<ProgrammeEntity>(), ref, back, now / 300_000) {
        if (ref == null) { value = emptyList(); return@produceState }
        value = graph.db.epg().programmesFor(listOf(ref), now - back * DAY, now + 2 * DAY)
        // GitHub #142: a Stalker portal's guide holds about a day of the past; the archive's other days come from it now.
        if (archive && channel != null && graph.stalkerPastDays.fill(channel, back)) value = graph.db.epg().programmesFor(listOf(ref), now - back * DAY, now + 2 * DAY)
    }
    return list
}

/** Where a channel's list starts: the programme on air, else the next one, else the last. */
fun onAirIndex(programmes: List<ProgrammeEntity>, now: Long): Int =
    programmes.indexOfFirst { it.stopMs > now }.let { if (it < 0) programmes.lastIndex else it }

/**
 * One channel's programmes as a list (GitHub issue #5): day, time, title, and ↺ on what can be watched again
 * from the archive. [selected]: the remote's place in it (TV); [onClick]: a tap (touch screens).
 */
@Composable
fun ChannelProgrammes(
    channel: ChannelEntity?,
    programmes: List<ProgrammeEntity>,
    now: Long,
    selected: Int?,
    state: LazyListState,
    modifier: Modifier = Modifier,
    /** Settings → Playback → Try catch-up even when the playlist says nothing about it (PR #39). */
    guessCatchup: Boolean = false,
    /** Phones (GitHub #146, trmdi): two lines of each programme's description under its title. */
    descriptions: Boolean = false,
    onClick: ((ProgrammeEntity) -> Unit)? = null,
) {
    Box(modifier.testTag("guide_channel_programmes")) {
        if (channel == null || programmes.isEmpty()) {
            Text(t("No programme information"), modifier = Modifier.align(Alignment.Center), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            return@Box
        }
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), userScrollEnabled = onClick != null, contentPadding = PaddingValues(vertical = 4.dp)) {
            itemsIndexed(programmes, key = { _, p -> p.id }) { i, p ->
                Column {
                    val day = dayLabel(p.startMs, now)
                    if (i == 0 || dayLabel(programmes[i - 1].startMs, now) != day) {
                        Text(day, modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp), style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                    }
                    // Never focusable: on a TV the guide takes the remote's keys in one place.
                    ProgrammeLine(channel, p, now, i == selected, guessCatchup, descriptions, if (onClick == null) Modifier else Modifier.focusProperties { canFocus = false }.clickable { onClick(p) })
                }
            }
        }
    }
}

@Composable
private fun ProgrammeLine(channel: ChannelEntity, p: ProgrammeEntity, now: Long, selected: Boolean, guessCatchup: Boolean, descriptions: Boolean, modifier: Modifier) {
    val live = p.startMs <= now && now < p.stopMs
    val replay = Catchup.available(Catchup.effectiveType(channel.catchupType, channel.catchupSource, guessCatchup), channel.catchupSource, channel.catchupDays, p.startMs, p.stopMs, now)
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)
            .background(if (selected) Tokens.Raised else if (live) ON_AIR else Color.Transparent, Tokens.SmallShape)
            .then(if (selected) Modifier.border(1.dp, Tokens.Selector.copy(alpha = 0.45f), Tokens.SmallShape).testTag("guide_programme_selected") else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            formatTime(p.startMs), modifier = Modifier.width(56.dp),
            style = AppTextStyle(color = if (live) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
        )
        if (replay) Icon(Icons.Rounded.History, contentDescription = t("Catch-up"), tint = Tokens.Cyan, modifier = Modifier.size(14.dp))
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(
                // GitHub #33: a long title wraps (up to three lines) instead of being cut.
                p.title, maxLines = 3, overflow = TextOverflow.Ellipsis,
                style = AppTextStyle(
                    color = if (p.stopMs <= now && !selected) Tokens.TextSecondary else Tokens.Text,
                    fontSize = Tokens.BodySize, fontWeight = if (live || selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
            )
            if (descriptions) p.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("programme_description"), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
        }
    }
}

/** "TV guide · This channel" above the TV guide: Up from the top row reaches them, Left and Right switch, a click picks one. */
@Composable
internal fun GuideTabs(listView: Boolean, focused: Boolean, onPick: (list: Boolean) -> Unit) {
    val cable = LocalCableGuide.current
    Row(
        Modifier.padding(start = 4.dp, bottom = 6.dp).then(if (focused) Modifier.testTag("guide_tabs_focused") else Modifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((label, list) in listOf(t("TV guide") to false, t("This channel") to true)) {
            val on = list == listView
            val content = if (cable) CableStyle.Text else if (on && focused) Tokens.Background else if (on) Tokens.Text else Tokens.TextSecondary
            // New look: pills with an icon; the picked one filled (bright while the tabs have focus), the other outlined.
            Row(
                Modifier
                    .focusProperties { canFocus = false }
                    .clickable { onPick(list) }
                    .background(if (on && focused) { if (cable) CableStyle.Highlight else Tokens.Selector } else if (on) { if (cable) CableStyle.Cell else Tokens.Selected } else Color.Transparent, Tokens.PillShape)
                    .then(if (cable) Modifier else Modifier.border(1.dp, if (on) Tokens.Cyan.copy(alpha = 0.6f) else Tokens.Outline, Tokens.PillShape))
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!cable) Icon(if (list) Icons.Rounded.LiveTv else Icons.Rounded.CalendarMonth, null, tint = content, modifier = Modifier.size(16.dp))
                Text(label, style = AppTextStyle(color = content, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

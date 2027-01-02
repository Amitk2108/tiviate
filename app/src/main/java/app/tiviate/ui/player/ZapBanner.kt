package app.tiviate.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.data.NowNext
import app.tiviate.data.db.ChannelEntity
import app.tiviate.player.PlaybackState
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.Clock
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.progressOf
import app.tiviate.ui.components.minutesLeft
import app.tiviate.ui.components.rememberNow
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.t
import app.tiviate.ui.tf

/** Bottom info bar shown while zapping: channel, now/next, progress and stream badges. */
@Composable
fun ZapBanner(
    channel: ChannelEntity,
    info: NowNext?,
    playback: PlaybackState,
    showNumber: Boolean,
    requestInfo: (String) -> Unit,
    modifier: Modifier = Modifier,
    source: String? = null,
    catchup: app.tiviate.player.PlayerController.CatchupPlay? = null,
    /** The channel's place in a group that counts from 1 (discussion #56); null shows its own number. */
    number: Int? = null,
    /** The seek bar, drawn right above the channel info inside the fade: above the whole banner it floated over the
     *  fade's empty top, mid-screen on a phone held sideways (owner, 3 Dec). */
    above: @Composable () -> Unit = {},
    /** The seek bar shows (a channel that can be rewound): the programme's own progress line is left out (#150). */
    seekable: Boolean = false,
    playedAtMs: Long? = null,
) {
    LaunchedEffect(channel.epgRef) { channel.epgRef?.let(requestInfo) }
    val now = rememberNow()
    Box(
        modifier
            .fillMaxWidth()
            .background(if (app.tiviate.ui.theme.ThemeState.solidInfoBar) Brush.verticalGradient(listOf(Color.Black, Color.Black)) else Brush.verticalGradient(0f to Color.Transparent, 0.3f to Tokens.InfoScrim, 1f to Tokens.InfoScrim))
            // ↑ Dark behind all the words, fading only above them: the even fade left the channel name on its faintest part (Reddit, Tokyotree).
            .padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, top = 64.dp, bottom = 36.dp)
            .testTag("zap_banner"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            above()
            ChannelInfo(channel, info, playback, showNumber, playedAtMs ?: now, source, catchup, number, seekable)
        }
    }
}

/** Logo, number and name, stream badges, programme on now with progress, next programme and the clock. */
@Composable
fun ChannelInfo(channel: ChannelEntity, info: NowNext?, playback: PlaybackState, showNumber: Boolean, now: Long, source: String? = null, catchup: app.tiviate.player.PlayerController.CatchupPlay? = null, number: Int? = null, seekable: Boolean = false) {
    // An upright phone ("Fullscreen stays upright"): the chips, the times and the clock left the names no room at all.
    val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 480
    @Composable
    fun Title(text: String, modifier: Modifier = Modifier) =
        app.tiviate.ui.components.ScrollText(text, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium), modifier = modifier, scroll = true)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        ChannelLogo(channel, if (narrow) 64.dp else 88.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // "Show playlist and group name"
            source?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (showNumber) Text("${number ?: channel.number}", style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Bold))
                app.tiviate.ui.components.ScrollText(channel.name, modifier = Modifier.weight(1f, fill = false), style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold), scroll = true)
                if (!narrow && app.tiviate.ui.theme.ThemeState.showStreamBadges) Badges(playback)
            }
            if (narrow && app.tiviate.ui.theme.ThemeState.showStreamBadges) Badges(playback)
            val current = info?.now
            if (catchup != null) {
                // GitHub #229: from the archive, the programme being watched, not the one on air now (nor what's next).
                if (narrow) Title(catchup.title ?: t("Catch-up"))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${formatTime(catchup.startMs)} – ${formatTime(catchup.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                    if (!narrow) Text(catchup.title ?: t("Catch-up"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (current != null) {
                if (narrow) Title(current.title)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${formatTime(current.startMs)} – ${formatTime(current.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                    if (!narrow) Title(current.title, Modifier.weight(1f, fill = false))
                    // GitHub #150: with the seek bar shown, one bar is enough: the time left goes beside the title.
                    if (seekable) Text(tf("%d min left", minutesLeft(current.stopMs, now)), maxLines = 1, softWrap = false, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize), modifier = Modifier.testTag("info_min_left"))
                }
                if (!seekable) Row(Modifier.testTag("info_progress"), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    // GitHub #150: a fixed 520 dp left the text no room on a phone held sideways; squeezed to one letter a line, it
                    // stretched the bar over the whole screen. The line takes up to 520 dp of what the text leaves.
                    ProgressLine(progressOf(current.startMs, current.stopMs, now), Modifier.widthIn(max = 520.dp).weight(1f, fill = false))
                    Text(tf("%d min left", minutesLeft(current.stopMs, now)), maxLines = 1, softWrap = false, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                }
                info.next?.let { next ->
                    Text(tf("Next: %s  %s", formatTime(next.startMs), next.title), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (channel.epgRef != null) {
                // Discussion #212: a channel with no guide linked at all never gets one: the line is left out there.
                Text(t("No programme information"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            }
        }
        if (!narrow) Clock(TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Medium)) // the phone's status bar has it
    }
}

/** The playing stream's quality, frame rate, sound and its sound and subtitle languages, as tags. */
@Composable
internal fun streamBadges(p: PlaybackState): List<String> = buildList {
    if (p.videoHeight > 0) add(resolutionLabel(p.videoHeight, p.videoWidth))
    p.frameRate?.let { add("${"%.0f".format(it)} fps") }
    p.bitrateKbps?.let { add("%.1f Mbps".format(it / 1000f)) }
    p.audioLabel?.let { add(it) }
    // Discussion #173: which sound tracks and subtitles the channel has.
    if (p.audioLanguages.size >= 2) add("${t("Audio")}: ${languagesBadge(p.audioLanguages)}")
    if (p.subtitleLanguages.isNotEmpty()) add("${t("Subtitles")}: ${languagesBadge(p.subtitleLanguages)}")
}

@Composable
private fun Badges(p: PlaybackState) = BadgeRow(streamBadges(p), Modifier.testTag("stream_badges"))

@Composable
internal fun BadgeRow(labels: List<String>, modifier: Modifier = Modifier) {
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEach {
            Text(
                it,
                style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium),
                modifier = Modifier.background(Tokens.Raised, Tokens.SmallShape).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

/** "DE · EN" for tracks' languages, each once; how many tracks there are when none says its language. */
internal fun languagesBadge(languages: List<String?>): String =
    languages.mapNotNull { l -> l?.let { java.util.Locale.forLanguageTag(it).language.uppercase().takeIf { s -> s.length in 2..3 && s != "UND" && s != "MUL" } } }
        .distinct().joinToString(" · ").ifEmpty { languages.size.toString() }

/**
 * The nearest usual name for a picture [height] high (and [width] wide, when known): GitHub #186 had 1216×684 called
 * "576p". A wide film letterboxed in the stream (1920×800) is named by its width.
 */
fun resolutionLabel(height: Int, width: Int = 0): String {
    val h = maxOf(height, width * 9 / 16)
    return when {
        h >= 1800 -> "4K"
        h >= 900 -> "1080p"
        h >= 648 -> "720p"
        h >= 528 -> "576p"
        else -> "${height}p"
    }
}

package app.tiviate.ui.search

import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import androidx.tv.material3.Text
import app.tiviate.data.Category
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.FocusRoom
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.guide.GroupEntry
import app.tiviate.ui.guide.groupEntries
import app.tiviate.ui.library.Chip
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf

/** Sports Mode for this run of Tiviate, and the game a sports notification was tapped for. */
object SportsMode {
    /**
     * Sports is the home: the leagues on the left, the day's games, the game picked playing on top, Live TV inside.
     * Settings → Sports → Open Tiviate in Sports Mode turns it on at the start; the Sports screen enters and leaves it.
     */
    var on by mutableStateOf(false)

    /** "league|id" of the game a notification was tapped for: the Sports screen opens on it, once. */
    var pendingGame by mutableStateOf<String?>(null)
}

/** The left column's Live TV in Sports Mode (MY_TEAMS-style key for the board's league filter). */
internal const val LIVE_TV = "\u0000live-tv"

/**
 * Sports Mode's Live TV: the active playlist's groups (as the guide lists them: Favorites, All channels, Recent, your
 * groups, the provider's) and the chosen group's channels. OK on a channel is [onPlay] (it plays on top; OK again
 * goes fullscreen). A kids profile sees its own groups only (the channel queries keep to them). [onGames]: a chip
 * back to the games first (phones; a TV has the left column).
 */
@Composable
internal fun SportsLiveTv(playlistId: Long?, current: ChannelEntity?, onPlay: (ChannelEntity) -> Unit, modifier: Modifier = Modifier, onGames: (() -> Unit)? = null) {
    val graph = LocalGraph.current
    if (playlistId == null) return
    val groups by remember(playlistId) { graph.channels.groups(playlistId) }.collectAsStateWithLifecycle(emptyList())
    val custom by remember { graph.channels.customGroups() }.collectAsStateWithLifecycle(emptyList())
    val picks = remember(groups, custom, playlistId) {
        groupEntries(groups, emptyList(), playlistId, custom).filterIsInstance<GroupEntry.Pick>()
    }
    // The group the guide had last, as the guide itself opens.
    var selected by remember(playlistId) { mutableStateOf<Category?>(null) }
    LaunchedEffect(playlistId) {
        if (selected == null) selected = graph.channels.restoreGroup(playlistId, graph.settings.settings.first().lastGroup)
    }
    val shown = selected
    val channels = remember(playlistId, shown) { shown?.let { graph.channels.page(playlistId, it) } ?: flowOf<androidx.paging.PagingData<ChannelEntity>>() }.collectAsLazyPagingItems()
    Column(modifier.testTag("sports_live_tv"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LazyRow(Modifier.roomForFocus().testTag("sports_live_tv_groups"), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onGames != null) item { Chip(t("Games"), false, "sports_live_tv_games", onClick = onGames) }
            itemsIndexed(picks, key = { _, p -> p.category.toString() }) { i, p ->
                Chip(p.label, p.category == shown, "sports_live_tv_group_$i") { selected = p.category }
            }
        }
        if (shown != null && channels.itemCount == 0 && channels.loadState.refresh !is androidx.paging.LoadState.Loading) {
            Text(t("No channels in this group."), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(250.dp),
            modifier = Modifier.weight(1f).fillMaxWidth().focusRestorer().testTag("sports_live_tv_channels"),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            // Room inside the grid for a focused row's ring (scroll containers clip at their edges).
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            items(channels.itemCount, key = channels.itemKey { it.id }) { i ->
                val c = channels[i]
                FocusSurface(onClick = { c?.let(onPlay) }, modifier = Modifier.fillMaxWidth().testTag("sports_live_tv_channel_$i"), shape = Tokens.RowShape) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        c?.let { ChannelLogo(it, 36.dp) }
                        Text(
                            c?.name.orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                            style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold),
                        )
                        if (c != null && c.stableKey == current?.stableKey && c.playlistId == current.playlistId) app.tiviate.ui.guide.PlayingBars("sports_live_tv_playing")
                    }
                }
            }
        }
    }
}

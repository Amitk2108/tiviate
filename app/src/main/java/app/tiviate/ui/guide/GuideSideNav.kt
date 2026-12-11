package app.tiviate.ui.guide

import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.tv.material3.Icon
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.data.Category
import app.tiviate.data.db.CategoryRow
import app.tiviate.data.db.CustomGroupEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.t
import app.tiviate.ui.tf

/**
 * Keeps the shown group in step with the viewer's own groups: a renamed group shows its new name, a
 * deleted one falls back to All channels (instead of an empty list pointing at a group that is gone).
 */
@Composable
fun FollowCustomGroup(category: Category, customGroups: List<CustomGroupEntity>, select: (Category) -> Unit) {
    var seen by androidx.compose.runtime.saveable.rememberSaveable(category) { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(category, customGroups) {
        val c = category as? Category.Custom ?: return@LaunchedEffect
        val g = customGroups.firstOrNull { it.id == c.id }
        when {
            g != null -> { seen = true; if (g.name != c.name) select(Category.Custom(g.id, g.name)) }
            seen -> select(Category.All) // it was there, now it's deleted (an empty list at start isn't "deleted")
        }
    }
}

/** Where focus is on the guide screen: the grid, the groups column (Left), or the side menu (Left again). */
enum class SideNav { GRID, GROUPS, RAIL }

sealed interface GroupEntry {
    data class Pick(val category: Category, val label: String, val count: Int?) : GroupEntry
    /** Another playlist: OK switches to it. */
    data class SwitchPlaylist(val playlist: PlaylistEntity) : GroupEntry
    /** A section's title in [groupTree]: "All playlists" (null), or the playlist in use, which OK closes and opens again. */
    data class Header(val playlist: PlaylistEntity?) : GroupEntry
}

/** Favorites, All channels, Recent, your own groups, the provider's groups, then the other playlists (if any). */
fun groupEntries(
    groups: List<CategoryRow>,
    playlists: List<PlaylistEntity>,
    activeId: Long?,
    custom: List<CustomGroupEntity> = emptyList(),
    showAll: Boolean = true,
    showFavorites: Boolean = true,
    showRecent: Boolean = true,
    favoritesOnly: Boolean = false,
    showCatchup: Boolean = false,
): List<GroupEntry> = buildList {
    if (showFavorites || favoritesOnly) add(GroupEntry.Pick(Category.Favorites, t("Favorites"), null))
    if ((showFavorites || favoritesOnly) && playlists.count { it.enabled } > 1) add(GroupEntry.Pick(Category.AllFavorites, t("Global favorites"), null))
    if (!favoritesOnly) {
        if (showAll) add(GroupEntry.Pick(Category.All, t("All channels"), groups.sumOf { it.count }.takeIf { it > 0 }))
        if (showRecent) add(GroupEntry.Pick(Category.Recent, t("Recent"), null))
        if (showRecent && playlists.count { it.enabled } > 1) add(GroupEntry.Pick(Category.AllRecent, t("Recent from all playlists"), null))
        if (showCatchup) add(GroupEntry.Pick(Category.CatchUp, t("Catch-up"), null))
        custom.forEach { add(GroupEntry.Pick(Category.Custom(it.id, it.name), it.name, null)) }
        groups.forEach { g -> g.name?.let { add(GroupEntry.Pick(Category.Group(it), g.shownName ?: it, g.count)) } }
    }
    playlists.filter { it.id != activeId && it.enabled }.forEach { add(GroupEntry.SwitchPlaylist(it)) }
}

/** The lists every enabled playlist shares, at the top of [groupTree] under "All playlists". */
internal fun isAllPlaylists(c: Category) = c == Category.AllFavorites || c == Category.AllRecent

/**
 * Several playlists (Reddit, LAUNCHdano; owner 11 Dec): "All playlists" with their favourites and recents, then each
 * playlist as a section in the playlists' order, the one in use open with its groups and the others closed (OK on one
 * switches to it). One playlist's groups at a time; one playlist alone keeps the plain list ([flat] as it is).
 */
internal fun <T> playlistSections(
    flat: List<T>, playlists: List<PlaylistEntity>, activeId: Long?,
    shared: (T) -> Boolean, own: (T) -> Boolean, header: (PlaylistEntity?) -> T, other: (PlaylistEntity) -> T,
): List<T> {
    val on = playlists.filter { it.enabled }
    if (on.size < 2 || on.none { it.id == activeId }) return flat
    val all = flat.filter(shared)
    return buildList {
        if (all.isNotEmpty()) { add(header(null)); addAll(all) }
        on.forEach { p -> if (p.id == activeId) { add(header(p)); addAll(flat.filter(own)) } else add(other(p)) }
    }
}

/** [entries] with the open playlist closed: its groups (everything after its header up to the next non-group) go. */
internal fun <T> closedSection(entries: List<T>, openHeader: (T) -> Boolean, group: (T) -> Boolean): List<T> {
    val h = entries.indexOfFirst(openHeader)
    if (h < 0) return entries
    val end = (h + 1 until entries.size).firstOrNull { !group(entries[it]) } ?: entries.size
    return entries.subList(0, h + 1) + entries.subList(end, entries.size)
}

fun groupTree(flat: List<GroupEntry>, playlists: List<PlaylistEntity>, activeId: Long?): List<GroupEntry> = playlistSections(
    flat, playlists, activeId,
    shared = { it is GroupEntry.Pick && isAllPlaylists(it.category) },
    own = { it is GroupEntry.Pick && !isAllPlaylists(it.category) },
    header = { GroupEntry.Header(it) }, other = { GroupEntry.SwitchPlaylist(it) },
)

fun closeSection(entries: List<GroupEntry>): List<GroupEntry> =
    closedSection(entries, { it is GroupEntry.Header && it.playlist != null }, { it is GroupEntry.Pick })

/** "Catch-up" is offered when its setting is on and a channel of the playlist has an archive (an empty one trapped the remote, Reddit). */
@Composable
fun rememberShowCatchup(playlistId: Long?, setting: Boolean): Boolean {
    val graph = app.tiviate.ui.LocalGraph.current
    val has by remember(playlistId) { playlistId?.let { graph.db.channels().hasCatchup(it) } ?: kotlinx.coroutines.flow.flowOf(false) }
        .collectAsStateWithLifecycle(false)
    return setting && has
}

private fun Modifier.leftRight(onLeft: () -> Unit, onRight: () -> Unit) = onPreviewKeyEvent { e ->
    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    when (e.key) {
        Key.DirectionLeft -> { onLeft(); true }
        Key.DirectionRight -> { onRight(); true }
        else -> false
    }
}

@Composable
fun GroupsColumn(
    playlistName: String?,
    entries: List<GroupEntry>,
    selected: Category,
    onPick: (Category) -> Unit,
    onSwitch: (PlaylistEntity) -> Unit,
    onLeft: () -> Unit,
    onRight: () -> Unit,
    onBrowse: (Category) -> Unit = {},
    /** False while the side menu (Left again) has the focus; coming back puts it on the current group. */
    active: Boolean = true,
    /** Hold OK on a group (GitHub #14: its rename / hide / lock menu). */
    onHold: (Category) -> Unit = {},
) {
    val counts = app.tiviate.ui.player.groupCountsShown()
    // Playlists as sections ([groupTree]): OK on the open one closes it, and opens it again.
    val tree = entries.any { it is GroupEntry.Header }
    var open by remember { androidx.compose.runtime.mutableStateOf(true) }
    val shown = if (open) entries else closeSection(entries)
    val first = remember { FocusRequester() }
    // Focus starts on the group the column opened on; moving through the groups then shows each one's
    // channels (onBrowse) without pulling the focus back here.
    val openedOn = remember { selected }
    // Counted on the whole list, so closing and opening the section doesn't move the focus.
    val openedIndex = entries.indexOfFirst { it is GroupEntry.Pick && it.category == openedOn }.coerceAtLeast(0)
    // A closed section's group isn't listed: its header stands in.
    val selectedIndex = shown.indexOfFirst { it is GroupEntry.Pick && it.category == selected }.takeIf { it >= 0 }
        ?: shown.indexOfFirst { it is GroupEntry.Header && it.playlist != null }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (openedIndex - 4).coerceAtLeast(0))
    // Keyed on the index: the groups often arrive after the column opens, which moves the current group.
    // Not keyed on the selection (it trails the focus while browsing, and would pull the focus back).
    // Coming back from the side menu, the focus returns to the group being shown, not the first one.
    LaunchedEffect(openedIndex, active) { if (active) focusSoon(first) }
    // Reddit (pawdog): a long Left jumps to the other playlists at the end of a long list; a short Left still opens the side menu.
    val playlistsAt = shown.indexOfFirst { it is GroupEntry.SwitchPlaylist }
    val playlistFocus = remember { FocusRequester() }
    val leftPress = remember { app.tiviate.ui.components.LongPressDetector() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val browse = app.tiviate.ui.player.rememberSettledBrowse(onBrowse)
    Column(
        Modifier
            .width(280.dp)
            .fillMaxHeight()
            // Full height, with the right-hand corners rounded at the top and bottom.
            .background(Tokens.Surface, RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp))
            .padding(top = 22.dp, start = 12.dp, end = 12.dp)
            .onPreviewKeyEvent { e ->
                if (e.key != Key.DirectionLeft || playlistsAt < 0) return@onPreviewKeyEvent false
                when (leftPress.onKey(e.nativeKeyEvent)) {
                    app.tiviate.ui.components.KeyAction.Short -> onLeft()
                    app.tiviate.ui.components.KeyAction.Long -> scope.launch { listState.scrollToItem(playlistsAt); focusSoon(playlistFocus) }
                    app.tiviate.ui.components.KeyAction.None -> Unit
                }
                true
            }
            .leftRight(onLeft) { browse.flush(); onRight() }
            .testTag("guide_groups"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Heading: the playlist these groups belong to (the sections name their own).
        playlistName?.takeIf { !tree }?.let {
            Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(30.dp).background(Tokens.BrandGradient, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.PlaylistPlay, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(18.dp))
                }
                Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Bold))
            }
        }
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(shown.size) { i ->
                val e = shown[i]
                if (e is GroupEntry.Header && e.playlist == null) {
                    Text(
                        t("All playlists"), modifier = Modifier.padding(start = 12.dp, top = 4.dp).testTag("group_header_all"),
                        style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                    )
                    return@items
                }
                val (label, isSelected) = when (e) {
                    is GroupEntry.Pick -> e.label to (e.category == selected)
                    is GroupEntry.SwitchPlaylist -> (if (tree) e.playlist.name else tf("Playlist: %s", e.playlist.name)) to false
                    is GroupEntry.Header -> e.playlist!!.name to false
                }
                val icon = when (e) {
                    is GroupEntry.SwitchPlaylist, is GroupEntry.Header -> Icons.Rounded.PlaylistPlay
                    is GroupEntry.Pick -> when (e.category) {
                        Category.Favorites, Category.AllFavorites -> Icons.Rounded.Star
                        Category.All -> Icons.Rounded.LiveTv
                        Category.Recent, Category.AllRecent, Category.CatchUp -> Icons.Rounded.History
                        is Category.Custom -> Icons.Rounded.Bookmark
                        is Category.Group -> Icons.Rounded.Folder
                    }
                }
                val count = (e as? GroupEntry.Pick)?.count?.takeIf { counts }
                FocusSurface(
                    onClick = {
                        browse.flush()
                        when (e) {
                            is GroupEntry.Pick -> onPick(e.category)
                            is GroupEntry.SwitchPlaylist -> onSwitch(e.playlist)
                            is GroupEntry.Header -> open = !open
                        }
                    },
                    onLongClick = (e as? GroupEntry.Pick)?.let { p -> { onHold(p.category) } },
                    modifier = (if (i == selectedIndex) Modifier.focusRequester(first) else Modifier)
                        .then(if (i == playlistsAt) Modifier.focusRequester(playlistFocus) else Modifier)
                        // A section's lists sit a little in from its title.
                        .padding(start = if (tree && e is GroupEntry.Pick) 12.dp else 0.dp)
                        .fillMaxWidth()
                        .onFocusChanged { if (it.isFocused && e is GroupEntry.Pick) browse.focus(e.category) }
                        .testTag(
                            "group_" + when (e) {
                                is GroupEntry.Pick -> e.label
                                is GroupEntry.SwitchPlaylist -> "playlist_${e.playlist.id}"
                                is GroupEntry.Header -> "header_${e.playlist?.id}"
                            },
                        ),
                    container = if (isSelected) Tokens.Selected else Color.Transparent,
                    shape = Tokens.SmallShape,
                    scale = 1.02f,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(icon, contentDescription = null, tint = if (isSelected) Tokens.Cyan else Tokens.TextSecondary, modifier = Modifier.size(20.dp))
                        Text(
                            label,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = if (isSelected) Tokens.Cyan else Tokens.Text,
                                fontSize = Tokens.BodySize,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                        )
                        // A section: ^ open, v closed (the others open by switching to them).
                        if (tree && e !is GroupEntry.Pick) Icon(
                            if (e is GroupEntry.Header && open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.size(20.dp),
                        )
                        // Channel count as a quiet badge on the right.
                        count?.let {
                            Text(
                                "$it",
                                style = TextStyle(color = if (isSelected) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.background(Tokens.Raised, Tokens.PillShape).padding(horizontal = 9.dp, vertical = 2.dp).testTag("group_count"),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The side menu's entries a screen can be on. */
enum class RailItem { TV, LIBRARY }

/** One entry of the side menu. */
private class RailEntryRow(val icon: ImageVector, val label: String, val tag: String, val onClick: () -> Unit, val selected: Boolean = false)

/**
 * The side menu: the playlist (several of them: OK picks another, GitHub #70), Search, TV (this screen), Sports (with a
 * guide or scores), Radar (with a guide, GitHub #77), Movies & Series, Recordings, and the profile and Settings at the bottom.
 */
@Composable
fun NavRail(
    onSearch: () -> Unit, onTv: () -> Unit, onSettings: () -> Unit, onLibrary: (() -> Unit)? = null, onRecordings: () -> Unit = {},
    onSports: (() -> Unit)? = null,
    onRadar: (() -> Unit)? = null,
    /** Several playlists: the active one's name, and OK to choose another. */
    playlistName: String? = null, onPlaylists: (() -> Unit)? = null,
    /** Profiles on: who is watching, to switch. */
    profileName: String? = null, onProfile: () -> Unit = {},
    /** The screen the menu is on (marked), and the entry that takes the focus when it opens (none: it doesn't take it). */
    here: RailItem = RailItem.TV, focusFirst: RailItem? = RailItem.TV,
    /** Right: by default the groups beside it ([onTv]). */
    onRight: () -> Unit = onTv,
) {
    val top = buildList {
        onPlaylists?.let { add(RailEntryRow(Icons.Rounded.PlaylistPlay, playlistName ?: t("Playlists"), "rail_playlists", it)) }
        add(RailEntryRow(Icons.Rounded.Search, t("Search"), "rail_search", onSearch))
        add(RailEntryRow(Icons.Rounded.LiveTv, "TV", "rail_tv", onTv, selected = here == RailItem.TV))
        onSports?.let { add(RailEntryRow(Icons.Rounded.SportsSoccer, t("Sports"), "rail_sports", it)) }
        onRadar?.let { add(RailEntryRow(Icons.Rounded.Radar, t("Radar"), "rail_radar", it)) }
        onLibrary?.let { add(RailEntryRow(Icons.Rounded.Movie, t("Movies & Series"), "rail_library", it, selected = here == RailItem.LIBRARY)) }
        add(RailEntryRow(Icons.Rounded.FiberManualRecord, t("Recordings"), "rail_recordings", onRecordings))
    }
    val bottom = buildList {
        profileName?.let { add(RailEntryRow(Icons.Rounded.Person, it, "rail_profile", onProfile)) }
        add(RailEntryRow(Icons.Rounded.Settings, t("Settings"), "rail_settings", onSettings))
    }
    val all = top + bottom
    // Up/Down stay inside the menu (the groups column beside it would otherwise be "closer"); entries come and go
    // (Movies & Series shows once its titles are counted), so each one's neighbours are worked out here.
    val focus = remember(all.map { it.tag }) { all.associate { it.tag to FocusRequester() } }
    val tv = focus.getValue("rail_tv")
    LaunchedEffect(Unit) { if (focusFirst != null) focusSoon(if (focusFirst == RailItem.LIBRARY) focus["rail_library"] ?: tv else tv) }
    // Movies & Series shows once its titles are counted: the focus moves there when it does.
    LaunchedEffect(onLibrary != null) { if (focusFirst == RailItem.LIBRARY) focus["rail_library"]?.let { focusSoon(it) } }
    @Composable
    fun Entry(e: RailEntryRow) {
        val i = all.indexOf(e)
        RailRow(
            e.icon, e.label, e.tag, e.onClick,
            Modifier.focusRequester(focus.getValue(e.tag)).focusProperties {
                up = all.getOrNull(i - 1)?.let { focus.getValue(it.tag) } ?: FocusRequester.Cancel
                down = all.getOrNull(i + 1)?.let { focus.getValue(it.tag) } ?: FocusRequester.Cancel
            },
            selected = e.selected,
        )
    }
    Column(
        Modifier
            .width(200.dp)
            .fillMaxHeight()
            .background(Tokens.Background, RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp))
            .padding(vertical = 20.dp, horizontal = 10.dp)
            .leftRight(onLeft = {}, onRight = onRight)
            .testTag("guide_rail"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(t("Tiviate"), modifier = Modifier.padding(start = 14.dp, bottom = 20.dp), style = TextStyle(brush = Tokens.BrandGradient, fontSize = Tokens.TitleSize, fontWeight = FontWeight.Bold))
        top.forEach { Entry(it) }
        Spacer(Modifier.weight(1f))
        bottom.forEach { Entry(it) }
    }
}

@Composable
private fun RailRow(icon: ImageVector, label: String, tag: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false) {
    FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth().testTag(tag), container = if (selected) Tokens.Selected else Color.Transparent, shape = Tokens.SmallShape, scale = 1.02f) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, contentDescription = null, tint = if (selected) Tokens.Cyan else Tokens.Text, modifier = Modifier.size(22.dp))
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
        }
    }
}

package app.tiviate.ui.guide

import app.tiviate.ui.theme.AppTextStyle
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.AutoAwesome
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
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.compositeOver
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
    allPlaylistsChannels: Boolean = false,
): List<GroupEntry> = buildList {
    if (showFavorites || favoritesOnly) add(GroupEntry.Pick(Category.Favorites, t("Favorites"), null))
    if ((showFavorites || favoritesOnly) && playlists.count { it.enabled } > 1) add(GroupEntry.Pick(Category.AllFavorites, t("Global favorites"), null))
    if (!favoritesOnly) {
        if (showAll) add(GroupEntry.Pick(Category.All, t("All channels"), groups.sumOf { it.count }.takeIf { it > 0 }))
        if (allPlaylistsChannels && playlists.count { it.enabled } > 1) add(GroupEntry.Pick(Category.AllChannels, t("All channels in all playlists"), null))
        if (showRecent) add(GroupEntry.Pick(Category.Recent, t("Recent"), null))
        if (showRecent && playlists.count { it.enabled } > 1) add(GroupEntry.Pick(Category.AllRecent, t("Recent from all playlists"), null))
        if (showCatchup) add(GroupEntry.Pick(Category.CatchUp, t("Catch-up"), null))
        custom.forEach { add(GroupEntry.Pick(Category.Custom(it.id, it.name), it.name, null)) }
        groups.forEach { g -> g.name?.let { add(GroupEntry.Pick(Category.Group(it), g.shownName ?: it, g.count)) } }
    }
    playlists.filter { it.id != activeId && it.enabled }.forEach { add(GroupEntry.SwitchPlaylist(it)) }
}

/** The lists every enabled playlist shares, at the top of [groupTree] under "All playlists". */
internal fun isAllPlaylists(c: Category) = c == Category.AllFavorites || c == Category.AllRecent || c == Category.AllChannels || c is Category.Custom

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
    /** What kind of playlist it is (M3U link, Xtream Codes…), under its name. */
    playlistKind: String? = null,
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
    val cable = LocalCableGuide.current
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
    // Reddit (Djjubee): the groups loop as the channel list does ("Loop lists"): Up on the first goes to the last, Down on
    // the last to the first. The press itself only; a hold stops at the end.
    val graph = app.tiviate.ui.LocalGraph.current
    val topIndex = shown.indexOfFirst { !(it is GroupEntry.Header && it.playlist == null) }
    val bottomIndex = shown.lastIndex
    val topFocus = remember { FocusRequester() }
    val bottomFocus = remember { FocusRequester() }
    var focusedAt by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    Column(
        Modifier
            .width(268.dp)
            .fillMaxHeight()
            // Full height, with the right-hand corners rounded; a shade lighter than the side menu beside it.
            .background(if (cable) CableStyle.Column else Tokens.Raised, if (cable) androidx.compose.ui.graphics.RectangleShape else RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp))
            .padding(top = 20.dp, start = 12.dp, end = 12.dp)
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
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || e.nativeKeyEvent.repeatCount != 0 || topIndex < 0 || bottomIndex <= topIndex || !graph.settings.latest.wrapLists) return@onPreviewKeyEvent false
                when {
                    e.key == Key.DirectionUp && focusedAt == topIndex -> { scope.launch { listState.scrollToItem(bottomIndex); focusSoon(bottomFocus) }; true }
                    e.key == Key.DirectionDown && focusedAt == bottomIndex -> { scope.launch { listState.scrollToItem(topIndex); focusSoon(topFocus) }; true }
                    else -> false
                }
            }
            .testTag("guide_groups"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Heading: the playlist these groups belong to (the sections name their own), and what kind it is.
        playlistName?.takeIf { !tree }?.let {
            Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(38.dp).background(Tokens.BrandGradient, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.PlaylistPlay, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(20.dp))
                }
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, fontFamily = if (cable) CableStyle.Family else null))
                    playlistKind?.let { kind -> Text(kind, maxLines = 1, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
                }
            }
        }
        // Room inside the list for the focused row's zoom and ring, which the list's clip would cut flat.
        LazyColumn(state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 6.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(shown.size) { i ->
                val e = shown[i]
                if (e is GroupEntry.Header && e.playlist == null) {
                    Text(
                        t("All playlists"), modifier = Modifier.padding(start = 12.dp, top = 4.dp).testTag("group_header_all"),
                        style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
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
                    is GroupEntry.Pick -> groupIcon(e.category)
                }
                val count = (e as? GroupEntry.Pick)?.count?.takeIf { counts }
                // A thin line between your lists (Favorites, All channels, Recent…) and the provider's groups.
                val firstProviderGroup = e is GroupEntry.Pick && e.category is Category.Group &&
                    (shown.getOrNull(i - 1) as? GroupEntry.Pick)?.category?.let { it !is Category.Group } == true
                if (firstProviderGroup) Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).height(1.dp).background(Tokens.Outline.copy(alpha = 0.6f)))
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
                        .then(if (i == topIndex) Modifier.focusRequester(topFocus) else Modifier)
                        .then(if (i == bottomIndex) Modifier.focusRequester(bottomFocus) else Modifier)
                        // A section's lists sit a little in from its title.
                        .padding(start = if (tree && e is GroupEntry.Pick) 12.dp else 0.dp)
                        .fillMaxWidth()
                        .onFocusChanged { if (it.isFocused) { focusedAt = i; if (e is GroupEntry.Pick) browse.focus(e.category) } }
                        .testTag(
                            "group_" + when (e) {
                                is GroupEntry.Pick -> e.label
                                is GroupEntry.SwitchPlaylist -> "playlist_${e.playlist.id}"
                                is GroupEntry.Header -> "header_${e.playlist?.id}"
                            },
                        ),
                    container = if (!cable) groupRowColor(isSelected) else if (isSelected) CableStyle.Cell else Color.Transparent,
                    focusedContainer = if (cable) CableStyle.Highlight else Tokens.Focused,
                    focusBorder = if (cable) CableStyle.Highlight else Tokens.Cyan,
                    shape = if (cable) androidx.compose.ui.graphics.RectangleShape else Tokens.PillShape,
                    scale = if (cable) 1f else 1.02f,
                ) {
                    GroupRowContent(icon, label, isSelected, count, if (tree && e !is GroupEntry.Pick) e is GroupEntry.Header && open else null)
                }
            }
        }
    }
}

/** A group's icon (the guide's groups, the player's list). */
internal fun groupIcon(c: Category): ImageVector = when (c) {
    Category.Favorites, Category.AllFavorites -> Icons.Rounded.Star
    Category.All, Category.AllChannels -> Icons.Rounded.LiveTv
    Category.Recent, Category.AllRecent -> Icons.Rounded.History
    Category.CatchUp -> Icons.Rounded.Replay
    is Category.Custom -> Icons.Rounded.Bookmark
    is Category.Group -> Icons.Rounded.Folder
}

/** The container of a group row: the group on screen is tinted. */
internal fun groupRowColor(selected: Boolean): Color = if (selected) Tokens.Cyan.copy(alpha = 0.14f).compositeOver(Tokens.Raised) else Color.Transparent

/**
 * A group row's look, in the guide's groups and the player's list: an icon badge (a filled circle for the group on
 * screen), the name, an arrow for a playlist section ([expand]: open or closed; null: none), and the channel count.
 */
@Composable
internal fun GroupRowContent(icon: ImageVector, label: String, selected: Boolean, count: Int?, expand: Boolean? = null) {
    val cable = LocalCableGuide.current
    // The colours of the badge, its icon, the name and the count.
    val badge = if (cable) CableStyle.Cell else if (selected) Tokens.Cyan else Tokens.Cyan.copy(alpha = 0.16f).compositeOver(Tokens.Raised)
    val iconTint = if (cable) CableStyle.Text else if (selected) Tokens.Background else Tokens.Cyan
    val nameColor = if (cable) CableStyle.Text else if (selected) Tokens.Cyan else Tokens.Text
    val countColor = if (cable) CableStyle.Text else if (selected) Tokens.Cyan else Tokens.TextSecondary
    Row(
        Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(30.dp).background(badge, if (cable) androidx.compose.ui.graphics.RectangleShape else if (selected) CircleShape else RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(16.dp)) }
        app.tiviate.ui.components.ScrollText(
            label, modifier = Modifier.weight(1f),
            style = AppTextStyle(color = nameColor, fontSize = Tokens.BodySize, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, fontFamily = if (cable) CableStyle.Family else null),
        )
        if (expand != null) Icon(if (expand) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.size(20.dp))
        // Channel count as a quiet badge on the right.
        count?.let {
            Text(
                "$it",
                style = AppTextStyle(color = countColor, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold),
                modifier = Modifier.background(Tokens.Background.copy(alpha = 0.45f), Tokens.PillShape).padding(horizontal = 9.dp, vertical = 2.dp).testTag("group_count"),
            )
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
    /** "Ask Tiviate", the AI assistant (not in a kids profile). */
    onAssistant: (() -> Unit)? = null,
    /** Several playlists: the active one's name, and OK to choose another. */
    playlistName: String? = null, onPlaylists: (() -> Unit)? = null,
    /** Profiles on: who is watching, to switch. */
    profileName: String? = null, onProfile: () -> Unit = {},
    /** The screen the menu is on (marked), and the entry that takes the focus when it opens (none: it doesn't take it). */
    here: RailItem = RailItem.TV, focusFirst: RailItem? = RailItem.TV,
    /** Right: by default the groups beside it ([onTv]). */
    onRight: () -> Unit = onTv,
    /** The viewer's order of the entries and the hidden ones (Settings → Side menu, GitHub #198). */
    order: List<String> = app.tiviate.data.DEFAULT_MENU_ENTRIES,
    hidden: Set<String> = emptySet(),
) {
    val movable = buildMap {
        put("rail_search", RailEntryRow(Icons.Rounded.Search, t("Search"), "rail_search", onSearch))
        onAssistant?.let { put("rail_assistant", RailEntryRow(Icons.Rounded.AutoAwesome, t("Ask Tiviate"), "rail_assistant", it)) }
        put("rail_tv", RailEntryRow(Icons.Rounded.LiveTv, "TV", "rail_tv", onTv, selected = here == RailItem.TV))
        onSports?.let { put("rail_sports", RailEntryRow(Icons.Rounded.SportsSoccer, t("Sports"), "rail_sports", it)) }
        onRadar?.let { put("rail_radar", RailEntryRow(Icons.Rounded.Radar, t("Radar"), "rail_radar", it)) }
        onLibrary?.let { put("rail_library", RailEntryRow(Icons.Rounded.Movie, t("Movies & Series"), "rail_library", it, selected = here == RailItem.LIBRARY)) }
        put("rail_recordings", RailEntryRow(Icons.Rounded.FiberManualRecord, t("Recordings"), "rail_recordings", onRecordings))
    }
    // TV and the screen the menu is on never hide: the menu would lose its way back.
    val kept = setOf("rail_tv", if (here == RailItem.LIBRARY) "rail_library" else "rail_tv")
    val top = buildList {
        onPlaylists?.let { add(RailEntryRow(Icons.Rounded.PlaylistPlay, playlistName ?: t("Playlists"), "rail_playlists", it)) }
        order.filter { it in kept || it !in hidden }.mapNotNullTo(this) { movable[it] }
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
            // Profiles on: the person's first letter in a round badge, like an account picture.
            avatar = if (e.tag == "rail_profile") e.label.firstOrNull()?.uppercase() else null,
        )
    }
    // Design 1 ("Expressive rail"): a raised panel, the logo and name on top, every entry with an icon badge.
    Column(
        Modifier
            // With the groups beside it, 212 + 268 dp as the menu and groups took before: the guide keeps its room.
            .width(212.dp)
            .fillMaxHeight()
            .background(Tokens.Surface, RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp))
            .padding(top = 20.dp, bottom = 16.dp, start = 12.dp, end = 12.dp)
            .leftRight(onLeft = {}, onRight = onRight)
            .testTag("guide_rail"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.padding(start = 6.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // The logo layer of the adaptive icon (as on the welcome screen); the Play build's resources give TVphile's.
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.tiviate.R.mipmap.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(40.dp))
            Text(t("Tiviate"), maxLines = 1, style = AppTextStyle(color = Tokens.Text, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp))
        }
        top.forEach { Entry(it) }
        Spacer(Modifier.weight(1f))
        Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).height(1.dp).background(Tokens.Raised))
        bottom.forEach { Entry(it) }
    }
}

@Composable
private fun RailRow(icon: ImageVector, label: String, tag: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, avatar: String? = null) {
    FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth().testTag(tag), container = if (selected) Tokens.Selected else Color.Transparent, shape = Tokens.PillShape, scale = 1.03f) {
        Row(Modifier.padding(start = 6.dp, end = 12.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (avatar != null) {
                Box(Modifier.size(32.dp).background(Tokens.BrandGradient, CircleShape), contentAlignment = Alignment.Center) {
                    Text(avatar, style = AppTextStyle(color = Tokens.Text, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold))
                }
            } else {
                // The screen it is on: a filled circle; the others: a tonal square badge.
                Box(
                    Modifier.size(32.dp).background(
                        if (selected) Tokens.Cyan else Tokens.Cyan.copy(alpha = 0.16f).compositeOver(Tokens.Surface),
                        if (selected) CircleShape else RoundedCornerShape(10.dp),
                    ),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, contentDescription = null, tint = if (selected) Tokens.Background else Tokens.Cyan, modifier = Modifier.size(17.dp)) }
            }
            app.tiviate.ui.components.ScrollText(
                label,
                style = AppTextStyle(color = if (selected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
            )
        }
    }
}

package app.tiviate.ui.player

import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.Search
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.shape.RoundedCornerShape
import app.tiviate.ui.components.ListFocusRoom
import kotlinx.coroutines.launch
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.History
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import androidx.tv.material3.Text
import app.tiviate.data.Category
import app.tiviate.data.NowNext
import app.tiviate.data.db.CategoryRow
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.HoldStepper
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.progressOf
import app.tiviate.ui.components.rememberNow
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.components.RemoteImage
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import app.tiviate.ui.t
import app.tiviate.ui.tf

sealed interface RailEntry {
    data object Search : RailEntry
    data object Sports : RailEntry
    data class Pick(val category: Category, val label: String, val count: Int?) : RailEntry
    data class SwitchPlaylist(val playlist: PlaylistEntity) : RailEntry
    /** A section's title in [railTree]: "All playlists" (null), or the playlist in use, which OK closes and opens again. */
    data class Header(val playlist: PlaylistEntity?) : RailEntry
    data object Settings : RailEntry
}

fun railEntries(
    groups: List<CategoryRow>,
    playlists: List<PlaylistEntity>,
    activeId: Long?,
    custom: List<app.tiviate.data.db.CustomGroupEntity> = emptyList(),
    showAll: Boolean = true,
    showFavorites: Boolean = true,
    showRecent: Boolean = true,
    /** The playlist has a guide, or scores are on: Sports is offered. */
    sports: Boolean = false,
    favoritesOnly: Boolean = false,
    showCatchup: Boolean = false,
    allPlaylistsChannels: Boolean = false,
): List<RailEntry> = buildList {
    add(RailEntry.Search)
    if (sports) add(RailEntry.Sports)
    if (showAll && !favoritesOnly) add(RailEntry.Pick(Category.All, t("All channels"), groups.sumOf { it.count }.takeIf { it > 0 }))
    if (allPlaylistsChannels && !favoritesOnly && playlists.count { it.enabled } > 1) add(RailEntry.Pick(Category.AllChannels, t("All channels in all playlists"), null))
    if (showFavorites || favoritesOnly) add(RailEntry.Pick(Category.Favorites, t("Favorites"), null))
    if ((showFavorites || favoritesOnly) && playlists.count { it.enabled } > 1) add(RailEntry.Pick(Category.AllFavorites, t("Global favorites"), null))
    if (!favoritesOnly) {
        if (showRecent) add(RailEntry.Pick(Category.Recent, t("Recent"), null))
        if (showRecent && playlists.count { it.enabled } > 1) add(RailEntry.Pick(Category.AllRecent, t("Recent from all playlists"), null))
        if (showCatchup) add(RailEntry.Pick(Category.CatchUp, t("Catch-up"), null))
        custom.forEach { add(RailEntry.Pick(Category.Custom(it.id, it.name), it.name, null)) }
        groups.forEach { g -> g.name?.let { add(RailEntry.Pick(Category.Group(it), g.shownName ?: it, g.count)) } }
    }
    playlists.filter { it.id != activeId && it.enabled }.forEach { add(RailEntry.SwitchPlaylist(it)) }
    add(RailEntry.Settings)
}

/** The player's list as playlist sections ([app.tiviate.ui.guide.groupTree]): Search and Sports first, Settings last. */
fun railTree(flat: List<RailEntry>, playlists: List<PlaylistEntity>, activeId: Long?): List<RailEntry> {
    val middle = flat.filter { it is RailEntry.Pick || it is RailEntry.SwitchPlaylist }
    val sections = app.tiviate.ui.guide.playlistSections(
        middle, playlists, activeId,
        shared = { it is RailEntry.Pick && app.tiviate.ui.guide.isAllPlaylists(it.category) },
        own = { it is RailEntry.Pick && !app.tiviate.ui.guide.isAllPlaylists(it.category) },
        header = { RailEntry.Header(it) }, other = { RailEntry.SwitchPlaylist(it) },
    )
    if (sections === middle) return flat
    return flat.filter { it == RailEntry.Search || it == RailEntry.Sports } + sections + flat.filter { it == RailEntry.Settings }
}

fun closeRailSection(entries: List<RailEntry>): List<RailEntry> =
    app.tiviate.ui.guide.closedSection(entries, { it is RailEntry.Header && it.playlist != null }, { it is RailEntry.Pick })

fun categoryLabel(c: Category) = when (c) {
    Category.All -> t("All channels")
    Category.Favorites -> t("Favorites")
    Category.AllFavorites -> t("Global favorites")
    Category.AllChannels -> t("All channels in all playlists")
    Category.AllRecent -> t("Recent from all playlists")
    Category.Recent -> t("Recent")
    Category.CatchUp -> t("Catch-up")
    is Category.Group -> c.name
    is Category.Custom -> c.name
}

/**
 * Channel list over the left of the video, with an optional categories rail and a details card
 * for the focused channel (programme image, times, description and what's next).
 */
@OptIn(FlowPreview::class)
@Composable
fun ChannelPanel(
    channels: LazyPagingItems<ChannelEntity>,
    category: Category,
    current: ChannelEntity?,
    categoriesFocused: Boolean,
    railEntries: List<RailEntry>,
    favorites: Set<String>,
    nowNext: Map<String, NowNext>,
    showNumbers: Boolean,
    /** Number the rows 1, 2, 3… instead of the channels' own numbers ("Number favorites", in Favorites). */
    numberFromOne: Boolean = false,
    showProgramme: Boolean,
    showDescription: Boolean,
    initialIndex: Int,
    requestNowNext: (Collection<String>) -> Unit,
    onTune: (ChannelEntity) -> Unit,
    onRowMenu: (ChannelEntity) -> Unit = {},
    /** Hold OK on a group in the categories (GitHub #14: its rename / hide / lock menu). */
    onGroupMenu: (Category) -> Unit = {},
    autoplayDelaySec: Int = 0,
    onAutoplay: (ChannelEntity) -> Unit = {},
    onRail: (RailEntry) -> Unit,
    onOpenRail: () -> Unit,
    onCloseRail: () -> Unit,
    onBrowse: (Category) -> Unit = {},
    /** GitHub #198: Left past the groups (and the other playlists) opens the side menu; null: Left stops there. */
    onMenu: (() -> Unit)? = null,
    /** Raised by one when the channel menu closes: the row highlighted last (the one held) gets the focus back. */
    refocus: Int = 0,
    /** "Loop lists": a single Down on the last row goes to the first, Up on the first to the last. */
    wrap: Boolean = false,
    /** "Left goes back to aired programmes": on such a channel Left opens [onArchive], a held Left the groups. */
    hasArchive: (ChannelEntity) -> Boolean = { false },
    onArchive: (ChannelEntity) -> Unit = {},
    /** GitHub #83, #84 (TV): the focused channel's programmes beside the list; Right goes into them, OK [onProgramme]. */
    programmes: Boolean = false,
    /** Discussion #131: the focused channel's details card beside the list; off with [programmes] off = the list alone. */
    details: Boolean = true,
    /** An aired programme the channel's archive still has. */
    playable: (ChannelEntity, app.tiviate.data.db.ProgrammeEntity) -> Boolean = { _, _ -> false },
    onProgramme: (ChannelEntity, app.tiviate.data.db.ProgrammeEntity) -> Unit = { _, _ -> },
    /** "Preview in the channel list" (the video in a window at the top right): the programme's description goes under it. */
    descriptionUnderVideo: Boolean = false,
    /** Discussion #173: the playing stream's tags (quality, sound, its languages), shown with [current]'s details. */
    currentBadges: List<String> = emptyList(),
) {
    val programmeFocus = remember { FocusRequester() }
    // The programme the programmes column describes, for the space under the video window (discussion #121).
    var about by remember { mutableStateOf<app.tiviate.data.db.ProgrammeEntity?>(null) }
    val leftPress = remember { app.tiviate.ui.components.LongPressDetector() }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (initialIndex - 3).coerceAtLeast(0))
    val rowFocus = remember { FocusRequester() }
    var focused by remember { mutableStateOf<ChannelEntity?>(current) }
    // Play review (Jon Blacksmith): a guide without a single programme for the channel leaves its column out, as no guide does.
    val emptyGuides = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    // Each row's focus handle, to give the focus back to the row the channel menu was opened on.
    val rowHandles = remember(category) { HashMap<Long, FocusRequester>() }
    val now = rememberNow()
    val focusManager = LocalFocusManager.current
    // Autoplay: the channel you rest on starts playing after a short pause.
    LaunchedEffect(focused?.stableKey, autoplayDelaySec) {
        val f = focused ?: return@LaunchedEffect
        if (autoplayDelaySec <= 0 || categoriesFocused) return@LaunchedEffect
        delay(autoplayDelaySec * 1_000L)
        onAutoplay(f)
    }
    fun pageRows() = (listState.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(1)

    // Holding Up/Down steps on its own (faster the longer it is held): the remote's own repeats
    // arrive unevenly and every one restarts the focus scroll, which reads as stuttering.
    val holdScope = rememberCoroutineScope()
    // Loop lists (Reddit, a viewer's email): only the press itself wraps; a hold stops at the end as before.
    var focusedIndex by remember { mutableStateOf(-1) }
    val firstStep = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    /** The row that has the focus this moment; -1 while none has. */
    var rowInFocus by remember { mutableStateOf(-1) }
    val wrapping = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    // Reddit (Djjubee), Up on the first channel: the last rows load late, and once they are in, the list builds the row again
    // and its focus falls to the video behind (requestFocus() says neither, Compose 1.11). Asked until the row keeps it, or
    // the viewer presses the next key.
    fun wrapTo(index: Int) {
        wrapping[0]?.cancel()
        wrapping[0] = holdScope.launch {
            listState.scrollToItem(index)
            var kept = 0
            repeat(180) {
                // The list can reload meanwhile (report 452: 40 rows left of 9 671); peek past its end throws.
                if (index >= channels.itemCount) return@launch
                if (rowInFocus == index) {
                    if (++kept >= 40) return@launch
                } else {
                    kept = 0
                    channels.peek(index)?.id?.let { id -> runCatching { rowHandles.getOrPut(id) { FocusRequester() }.requestFocus() } }
                }
                delay(16)
            }
        }
    }
    LaunchedEffect(refocus) {
        if (refocus <= 0) return@LaunchedEffect
        val held = focused
        val at = focusedIndex
        focusSoon(held?.let { rowHandles[it.id] } ?: rowFocus)
        // The held row may have just left the list (Hide channel; Reddit, Tokyotree: Up/Down then started at the top): the
        // channel now in its place takes the focus.
        if (held == null || at < 0) return@LaunchedEffect
        val gone = kotlinx.coroutines.withTimeoutOrNull(2_000) {
            androidx.compose.runtime.snapshotFlow { channels.itemCount > 0 && channels.peek(at.coerceAtMost(channels.itemCount - 1))?.id.let { it != null && it != held.id } }
                .first { it }
        }
        if (gone == true) wrapTo(at.coerceAtMost(channels.itemCount - 1))
    }
    val hold = remember(wrap, channels, rowHandles) { HoldStepper { delta ->
        val first = firstStep.getAndSet(false)
        val last = channels.itemCount - 1
        when {
            last > 0 && delta > 0 && focusedIndex == last -> if (wrap && first) wrapTo(0)
            last > 0 && delta < 0 && focusedIndex == 0 -> if (wrap && first) wrapTo(last)
            else -> focusManager.moveFocus(if (delta < 0) FocusDirection.Up else FocusDirection.Down)
        }
    } }
    androidx.compose.runtime.DisposableEffect(hold) { onDispose { hold.stop() } }

    LaunchedEffect(listState, channels) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
            .debounce(120)
            // The list may have shrunk (category switch) since these indices were measured.
            .collect { indices -> requestNowNext(indices.filter { it < channels.itemCount }.mapNotNull { i -> channels.peek(i)?.epgRef }) }
    }
    // Deep in a long category the target row is a placeholder at first: focus it once it has loaded.
    val targetLoaded by remember(channels, initialIndex) {
        derivedStateOf { initialIndex < channels.itemCount && channels.peek(initialIndex) != null }
    }
    // Another group (or the start row moved): bring the start row on screen so it can take the focus.
    LaunchedEffect(category, initialIndex) {
        listState.scrollToItem((initialIndex - 3).coerceAtLeast(0))
    }
    // An empty group (Catch-up without archives, Favorites before the first one) has no row to focus: its message takes
    // the focus so Left and OK still lead back to the groups (Reddit: an empty group kept the remote stuck).
    val emptyFocus = remember { FocusRequester() }
    // DeepListTest: the list opens before its rows load. Taken for an empty group, the message got the focus, and when the
    // rows came it fell to the first one on screen, 4 above the playing channel. The message waits until loading is over,
    // and the start row is asked again (requestFocus() doesn't throw for a row not laid out yet, Compose 1.11) until a row
    // has the focus; then it stops, so a viewer already moving isn't pulled back.
    LaunchedEffect(categoriesFocused, initialIndex, channels) {
        if (categoriesFocused) return@LaunchedEffect
        repeat(120) {
            val loading = channels.loadState.refresh is androidx.paging.LoadState.Loading
            when {
                channels.itemCount > 0 -> runCatching { rowFocus.requestFocus() }
                !loading -> { runCatching { emptyFocus.requestFocus() }; return@LaunchedEffect }
            }
            delay(16)
            if (focusedIndex >= 0) return@LaunchedEffect
        }
    }
    // Another playlist's list (GitHub #242) loads after a row of the old one took the focus, and that row goes: asked again.
    val listedPlaylist by remember(channels) { derivedStateOf { channels.itemSnapshotList.items.firstOrNull()?.playlistId } }
    LaunchedEffect(listedPlaylist, categoriesFocused) {
        if (categoriesFocused) return@LaunchedEffect
        repeat(120) {
            if (rowInFocus >= 0 && rowInFocus == focusedIndex) return@LaunchedEffect // a loaded row, not a placeholder
            when {
                channels.itemCount > 0 -> runCatching { rowFocus.requestFocus() }
                channels.loadState.refresh !is androidx.paging.LoadState.Loading -> { runCatching { emptyFocus.requestFocus() }; return@LaunchedEffect }
            }
            delay(16)
        }
    }

    val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
    Row(Modifier.fillMaxSize()) {
        if (categoriesFocused) CategoriesRail(railEntries, category, onRail, onCloseRail, onBrowse, onGroupMenu, onMenu)
        Column(
            Modifier
                .width(if (descriptionUnderVideo) screenWidth * PreviewLayout.CHANNELS else 400.dp)
                .fillMaxHeight()
                .background(panelBackground())
                .padding(top = 24.dp, start = 16.dp, end = 12.dp)
                .testTag("channel_panel"),
        ) {
            // GitHub #79: a car screen gets this layout without a remote; tapping the group's name opens the groups, as Left does.
            Row(
                Modifier.padding(start = 4.dp, bottom = 10.dp).testTag("channel_panel_title")
                    .pointerInput(onOpenRail) { detectTapGestures { onOpenRail() } },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV) {
                    androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = t("Groups"), tint = Tokens.Cyan, modifier = Modifier.size(24.dp))
                }
                Box(Modifier.size(38.dp).background(Tokens.Cyan.copy(alpha = 0.16f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                    androidx.tv.material3.Icon(app.tiviate.ui.guide.groupIcon(category), contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(20.dp))
                }
                Text(
                    categoryLabel(category), modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = Tokens.Text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.2).sp),
                )
                if (channels.itemCount > 0 && groupCountsShown()) Text(
                    "${channels.itemCount}", modifier = Modifier.background(Tokens.Raised, Tokens.PillShape).padding(horizontal = 9.dp, vertical = 2.dp),
                    style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold),
                )
            }
            if (channels.itemCount == 0) {
                var emptyFocused by remember { mutableStateOf(false) }
                Column(
                    Modifier.padding(4.dp).fillMaxWidth()
                        .background(Tokens.Surface, RoundedCornerShape(16.dp))
                        .then(if (emptyFocused) Modifier.border(2.dp, Tokens.Cyan, RoundedCornerShape(16.dp)) else Modifier)
                        .padding(16.dp)
                        .testTag("channel_panel_empty").focusRequester(emptyFocus)
                        .onFocusChanged { emptyFocused = it.isFocused }
                        .onPreviewKeyEvent { e ->
                            val back = e.key == Key.DirectionLeft || e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                            if (back && e.type == KeyEventType.KeyDown) onOpenRail()
                            back
                        }
                        .focusable(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(t("No channels here yet"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                    // How a group like this fills up.
                    if (category == Category.Favorites || category == Category.AllFavorites) {
                        Text(t("Hold OK on a channel and choose Add to Favorites."), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) wrapping[0]?.cancel()
                        val archived = focused?.takeIf { e.key == Key.DirectionLeft && hasArchive(it) }
                        if (archived != null) {
                            when (leftPress.onKey(e.nativeKeyEvent)) {
                                app.tiviate.ui.components.KeyAction.Short -> onArchive(archived)
                                app.tiviate.ui.components.KeyAction.Long -> onOpenRail()
                                app.tiviate.ui.components.KeyAction.None -> Unit
                            }
                            return@onPreviewKeyEvent true
                        }
                        when (e.type) {
                            // Release stops the hold (the hold below is what moves the focus).
                            KeyEventType.KeyUp -> when (e.key) {
                                Key.DirectionUp, Key.DirectionDown -> { hold.stop(); true }
                                else -> false
                            }
                            KeyEventType.KeyDown -> when (e.key) {
                                Key.DirectionLeft -> { onOpenRail(); true }
                                // Into the focused channel's programmes (as soon as they're listed); a channel without a guide: Right goes on as before.
                                Key.DirectionRight -> (programmes && focused?.epgRef != null && focused?.epgRef !in emptyGuides).also { if (it) holdScope.launch { focusSoon(programmeFocus) } }
                                Key.DirectionUp, Key.DirectionDown -> {
                                    val delta = if (e.key == Key.DirectionUp) -1 else 1
                                    if (e.nativeKeyEvent.repeatCount == 0) { firstStep.set(true); hold.start(delta, holdScope) }
                                    true
                                }
                                // A page at a time: CH±, Pg± and RW/FF move the focus by one screen of rows.
                                Key.PageDown, Key.ChannelDown, Key.MediaFastForward -> { repeat(pageRows()) { focusManager.moveFocus(FocusDirection.Down) }; true }
                                Key.PageUp, Key.ChannelUp, Key.MediaRewind -> { repeat(pageRows()) { focusManager.moveFocus(FocusDirection.Up) }; true }
                                else -> false
                            }
                            else -> false
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 8.dp, bottom = 40.dp), // top: room for the first row's ring
            ) {
                items(count = channels.itemCount, key = channels.itemKey { it.id }, contentType = { "channel" }) { index ->
                    val channel = channels[index]
                    // The row the list starts on: the playing channel's place in this group, or the first row.
                    // (Keyed on the playing channel only, a group without it had no focusable row at all.)
                    val isTarget = index == initialIndex
                    ChannelRow(
                        channel = channel,
                        isPlaying = channel != null && channel.isSame(current),
                        isFavorite = channel != null && channel.stableKey in favorites,
                        info = if (showProgramme) channel?.epgRef?.let(nowNext::get) else null,
                        now = now,
                        showNumber = showNumbers,
                        number = if (numberFromOne) index + 1 else null,
                        modifier = (if (isTarget) Modifier.focusRequester(rowFocus) else Modifier)
                            .then(if (channel != null) Modifier.focusRequester(rowHandles.getOrPut(channel.id) { FocusRequester() }) else Modifier)
                            .onFocusChanged {
                                if (it.isFocused) rowInFocus = index else if (rowInFocus == index) rowInFocus = -1
                                if (it.isFocused && channel != null) { focused = channel; focusedIndex = index }
                            },
                        onClick = { channel?.let(onTune) },
                        onLongClick = { channel?.let(onRowMenu) },
                    )
                }
            }
        }
        if (!categoriesFocused) focused?.let { ch ->
            if (programmes && ch.epgRef != null && ch.epgRef !in emptyGuides) {
                val badges = if (ch.id == current?.id) currentBadges else emptyList()
                ProgrammeColumn(
                    ch, now, programmeFocus, showDescription && !descriptionUnderVideo, { playable(ch, it) }, { onProgramme(ch, it) },
                    onLeft = { runCatching { rowHandles[ch.id]?.requestFocus() } },
                    onAbout = { about = it },
                    onEmpty = { emptyGuides += ch.epgRef },
                    width = if (descriptionUnderVideo) screenWidth * PreviewLayout.PROGRAMMES else 360.dp,
                    badges = if (descriptionUnderVideo && showDescription) emptyList() else badges,
                )
                if (descriptionUnderVideo && showDescription) DescriptionUnderVideo(about, badges)
            } else if (details) DetailsCard(ch, ch.epgRef?.let(nowNext::get), now, showDescription, Modifier.weight(1f), if (ch.id == current?.id) currentBadges else emptyList())
        }
    }
}

/**
 * The channel list with the preview window, as shares of the screen's width (discussion #121's sketch, GitHub #127): the
 * channels, the programmes, then the whole video window with the description under it, both as wide as that third column.
 * With fixed widths a 960 dp TV left the third column 200 dp: the programmes hid most of the video, the description was a strip.
 */
/** A popup laid from the window's corner, whatever it was opened from. */
private object WholeScreen : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize,
    ) = androidx.compose.ui.unit.IntOffset.Zero
}

internal object PreviewLayout {
    const val CHANNELS = 0.31f
    const val PROGRAMMES = 0.28f

    /** The video window (16:9) and the description under it: the third column less a margin each side. */
    fun videoWidth(screenWidth: androidx.compose.ui.unit.Dp) = screenWidth * (1f - CHANNELS - PROGRAMMES) - Tokens.SafeMargin * 2
}

/**
 * Discussion #121 (puxxi2003): with the video in its window at the top right, the space under it was empty while the
 * description had four lines at the bottom of the programmes. Window and description are [PreviewLayout.videoWidth] wide.
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.DescriptionUnderVideo(p: app.tiviate.data.db.ProgrammeEntity?, badges: List<String> = emptyList()) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
        val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
        val width = PreviewLayout.videoWidth(screenWidth)
        val top = Tokens.SafeMargin + width * 9f / 16f + 16.dp
        val text = p?.description
        if (text == null && badges.isEmpty()) return@BoxWithConstraints
        Column(
            Modifier.align(Alignment.TopEnd).padding(top = top, end = Tokens.SafeMargin, bottom = Tokens.SafeMargin)
                .width(minOf(maxWidth - Tokens.SafeMargin, width))
                .background(panelBackground(), RoundedCornerShape(16.dp)).padding(18.dp).testTag("channel_programme_about_wide"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (p != null) {
                Text(p.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Bold))
                Text("${formatTime(p.startMs)} – ${formatTime(p.stopMs)}" + (p.episode?.let { "  ·  $it" } ?: ""), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
            if (badges.isNotEmpty()) BadgeRow(badges, Modifier.testTag("channel_stream_badges"))
            text?.let { Text(it, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, lineHeight = 18.sp)) }
        }
    }
}

/**
 * GitHub #83 (just this channel's programmes) and #84 (selivanoff2009: the archive beside the list, no extra screen): the
 * focused channel's programmes, the aired ones its archive still has above the one on now, the day's later ones below.
 * Left or Back returns to the channel; the focused programme's description shows at the bottom.
 */
@Composable
private fun ProgrammeColumn(
    channel: ChannelEntity, now: Long, entry: FocusRequester, showDescription: Boolean,
    playable: (app.tiviate.data.db.ProgrammeEntity) -> Boolean, onPick: (app.tiviate.data.db.ProgrammeEntity) -> Unit, onLeft: () -> Unit,
    /** The programme described (the focused one, else the one on now), for a description shown elsewhere. */
    onAbout: (app.tiviate.data.db.ProgrammeEntity?) -> Unit = {},
    onEmpty: () -> Unit = {},
    width: androidx.compose.ui.unit.Dp = 360.dp,
    /** Discussion #173: the playing stream's tags, when [channel] is the one playing. */
    badges: List<String> = emptyList(),
) {
    val graph = app.tiviate.ui.LocalGraph.current
    val archive = app.tiviate.core.catchup.Catchup.supported(channel.catchupType, channel.catchupSource)
    // Emptied only for another channel: the reload every 5 minutes keeps the rows (and the focus on one of them).
    var list by remember(channel.epgRef) { mutableStateOf(emptyList<app.tiviate.data.db.ProgrammeEntity>()) }
    LaunchedEffect(channel.epgRef, now / 300_000) {
        val ref = channel.epgRef ?: return@LaunchedEffect
        delay(250) // held Up/Down in the channels: only the row the focus rests on asks the guide
        val back = if (archive) (channel.catchupDays?.takeIf { it > 0 } ?: app.tiviate.core.catchup.Catchup.DEFAULT_DAYS).coerceAtMost(7) * 86_400_000L else 0L
        list = graph.db.epg().programmesFor(listOf(ref), now - back, now + 24 * 3_600_000L)
        if (list.isEmpty()) onEmpty()
    }
    // GitHub #153: while an archived programme of this channel plays, the list starts on it, not on what's live.
    val playing by graph.player.current.collectAsState()
    val catchup by graph.player.catchup.collectAsState()
    val from = catchup?.startMs?.takeIf { playing?.playlistId == channel.playlistId && playing?.stableKey == channel.stableKey } ?: now
    val nowIndex = list.indexOfFirst { it.stopMs > from }.coerceAtLeast(0)
    val state = rememberLazyListState()
    // Brought to what's on now once per channel, not at every reload (the viewer may have scrolled).
    LaunchedEffect(channel.epgRef, list.isNotEmpty()) { if (list.isNotEmpty()) state.scrollToItem((nowIndex - 2).coerceAtLeast(0)) }
    var shown by remember(channel.id) { mutableStateOf<app.tiviate.data.db.ProgrammeEntity?>(null) }
    var details by remember(channel.id) { mutableStateOf<app.tiviate.data.db.ProgrammeEntity?>(null) }
    // Its own window over the whole screen: Back closes it, and the programme keeps the focus for when it does.
    details?.let { p ->
        androidx.compose.ui.window.Popup(
            popupPositionProvider = WholeScreen, onDismissRequest = { details = null },
            properties = androidx.compose.ui.window.PopupProperties(focusable = true),
        ) { app.tiviate.ui.guide.ProgrammeDetailsDialog(p, p.startMs, p.stopMs) { details = null } }
    }
    // Back returns to the channel. (The system takes the Back key before the screen sees it, so a key handler can't.)
    var focusedHere by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = focusedHere) { onLeft() }
    Column(
        Modifier.width(width).fillMaxHeight().background(panelBackground())
            // A thin line between the channels and this channel's programmes.
            .drawBehind { drawLine(Tokens.Outline, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Offset(0f, size.height), 1.dp.toPx()) }
            .padding(top = 24.dp, start = 12.dp, end = 16.dp, bottom = 16.dp)
            .onFocusChanged { focusedHere = it.hasFocus }.testTag("channel_programmes"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.padding(start = 4.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            app.tiviate.ui.components.ChannelLogo(channel, 38.dp)
            Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold))
        }
        if (list.isEmpty()) Text(t("No programme information"), modifier = Modifier.padding(start = 8.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        LazyColumn(
            state = state,
            modifier = Modifier.weight(1f).onPreviewKeyEvent { e ->
                when {
                    e.key == Key.DirectionLeft -> { if (e.type == KeyEventType.KeyDown) onLeft(); true }
                    // GitHub #127 (selivanoff2009): Right shows the programme's whole description.
                    e.key == Key.DirectionRight -> { if (e.type == KeyEventType.KeyDown) shown?.let { details = it }; true }
                    else -> false
                }
            },
            verticalArrangement = Arrangement.spacedBy(2.dp),
            contentPadding = ListFocusRoom,
        ) {
            itemsIndexed(list, key = { _, p -> p.id }) { i, p ->
                val aired = p.stopMs <= now
                val onNow = p.startMs <= now && now < p.stopMs
                val canPlay = aired && playable(p)
                // A new day starts a little heading.
                val day = app.tiviate.ui.guide.dayLabel(p.startMs, now)
                if (i == 0 || app.tiviate.ui.guide.dayLabel(list[i - 1].startMs, now) != day) {
                    Text(day, modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
                }
                FocusSurface(
                    onClick = { onPick(p) },
                    modifier = (if (i == nowIndex) Modifier.focusRequester(entry) else Modifier).fillMaxWidth()
                        .onFocusChanged { if (it.isFocused) shown = p }
                        .testTag(if (onNow) "channel_programme_now" else if (canPlay) "channel_programme_archive" else "channel_programme"),
                    // The one on now stands out even without the focus.
                    container = if (onNow) Tokens.Cyan.copy(alpha = 0.12f).compositeOver(Tokens.Background) else androidx.compose.ui.graphics.Color.Transparent,
                    shape = RoundedCornerShape(12.dp), scale = 1.02f,
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(formatTime(p.startMs), modifier = Modifier.widthIn(min = 58.dp), maxLines = 1, style = TextStyle(color = if (onNow) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                            Text(
                                p.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = TextStyle(color = when { onNow -> Tokens.Cyan; aired && !canPlay -> Tokens.TextSecondary; else -> Tokens.Text }, fontSize = Tokens.BodySize, fontWeight = if (onNow) FontWeight.SemiBold else FontWeight.Normal),
                            )
                            if (p.isNew) app.tiviate.ui.components.NewBadge()
                            // The archive has it: OK plays it.
                            if (canPlay) androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.History, contentDescription = t("Catch-up"), tint = Tokens.TextSecondary, modifier = Modifier.size(16.dp))
                        }
                        if (onNow) ProgressLine(progressOf(p.startMs, p.stopMs, now), height = 2.dp)
                    }
                }
            }
        }
        // What the focused programme is about (or the one on now's, until the focus comes here).
        val about = shown ?: list.getOrNull(nowIndex)
        LaunchedEffect(about) { onAbout(about) }
        val aboutText = about?.description
        if ((showDescription && about != null && aboutText != null) || badges.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(Tokens.Surface, RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (badges.isNotEmpty()) BadgeRow(badges, Modifier.testTag("channel_stream_badges"))
                if (showDescription && about != null && aboutText != null) {
                    Text(about.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
                    Text(aboutText, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("channel_programme_about"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp))
                }
            }
        }
    }
}

@Composable
internal fun ChannelRow(
    channel: ChannelEntity?,
    isPlaying: Boolean,
    isFavorite: Boolean,
    info: NowNext?,
    now: Long,
    showNumber: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    /** Shown instead of the channel's own number (favourites counted from 1). */
    number: Int? = null,
    onLongClick: () -> Unit = {},
    /** Touch screens: a tap on the logo (instead of the row) shows the channel's programmes. */
    onLogoClick: (() -> Unit)? = null,
) {
    // Phones and tablets (GitHub #145, trmdi): the playing row is tinted instead of outlined, other rows' progress is grey,
    // and a › at the end opens the programmes as the logo does.
    val touch = onLogoClick != null
    FocusSurface(
        onClick = onClick, onLongClick = onLongClick,
        modifier = modifier.fillMaxWidth().height(64.dp).then(if (isPlaying && !touch) Modifier.border(1.5.dp, Tokens.LiveSoft, RoundedCornerShape(14.dp)) else Modifier),
        container = if (isPlaying && touch) Tokens.Selected else androidx.compose.ui.graphics.Color.Transparent, shape = RoundedCornerShape(14.dp), scale = 1.02f,
    ) {
        if (channel == null) return@FocusSurface
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showNumber) {
                Text("${number ?: channel.number}", modifier = Modifier.width(40.dp), style = TextStyle(color = if (isPlaying) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
            }
            if (onLogoClick == null) {
                ChannelLogo(channel, 48.dp)
            } else {
                androidx.compose.foundation.layout.Box(
                    Modifier.clickable(onClickLabel = t("Programmes"), role = androidx.compose.ui.semantics.Role.Button, onClick = onLogoClick)
                        .testTag("phone_channel_logo"),
                ) { ChannelLogo(channel, 48.dp) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    app.tiviate.ui.components.ScrollText(
                        (if (isFavorite) "★ " else "") + channel.name,
                        modifier = Modifier.weight(1f, fill = false),
                        maxLines = if (app.tiviate.ui.theme.ThemeState.twoLineNames) 2 else 1,
                        style = TextStyle(color = if (isPlaying) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold),
                    )
                    ArchiveMark(channel)
                    if (isPlaying) app.tiviate.ui.guide.PlayingBars("channel_playing")
                }
                val p = info?.now
                if (p != null) {
                    app.tiviate.ui.components.ScrollText(p.title, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    ProgressLine(progressOf(p.startMs, p.stopMs, now), height = 2.dp, color = if (touch && !isPlaying) Tokens.TextSecondary.copy(alpha = 0.55f) else Tokens.Cyan)
                }
            }
            if (onLogoClick != null) {
                androidx.compose.foundation.layout.Box(
                    Modifier.size(48.dp).clickable(onClickLabel = t("Programmes"), role = androidx.compose.ui.semantics.Role.Button, onClick = onLogoClick)
                        .testTag("phone_channel_programmes"),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.tv.material3.Icon(
                        androidx.compose.material.icons.Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = t("Programmes"),
                        tint = Tokens.TextSecondary, modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailsCard(channel: ChannelEntity, info: NowNext?, now: Long, showDescription: Boolean, modifier: Modifier, badges: List<String> = emptyList()) {
    Box(modifier.fillMaxHeight().padding(Tokens.SafeMargin).testTag("channel_details"), contentAlignment = Alignment.BottomEnd) {
        Column(
            Modifier.width(440.dp).background(panelBackground(), RoundedCornerShape(22.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val p = info?.now
            p?.iconUrl?.let { url ->
                RemoteImage(url, contentScale = androidx.compose.ui.layout.ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(200.dp).background(Tokens.Raised, Tokens.SmallShape)) // whole (#97)
            }
            Text(channel.name, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            if (badges.isNotEmpty()) BadgeRow(badges, Modifier.testTag("channel_stream_badges"))
            if (p != null) {
                Text(p.title, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${formatTime(p.startMs)} – ${formatTime(p.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    if (p.isNew) app.tiviate.ui.components.NewBadge()
                }
                ProgressLine(progressOf(p.startMs, p.stopMs, now))
                if (showDescription) p.description?.let { Text(it, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize), maxLines = 4, overflow = TextOverflow.Ellipsis) }
                info.next?.let { Text(tf("Next  %s  %s", formatTime(it.startMs), it.title), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                // A viewer's email: what's on later (the evening), under now and next.
                val graph = app.tiviate.ui.LocalGraph.current
                val later by androidx.compose.runtime.produceState(emptyList<app.tiviate.data.db.ProgrammeEntity>(), channel.epgRef, now / 300_000) {
                    val ref = channel.epgRef ?: return@produceState
                    delay(250) // held Up/Down: only the row the focus rests on asks the guide
                    value = graph.db.epg().programmesFor(listOf(ref), now, now + 12 * 3_600_000L).filter { it.startMs > now }.drop(1).take(5)
                }
                later.forEach {
                    Text("${formatTime(it.startMs)}  ${it.title}", modifier = Modifier.testTag("channel_later"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(t("No programme information"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            }
        }
    }
}

/**
 * Browsing groups with the focus: a group's channels load once the focus has rested on it a moment. Holding Up/Down
 * through many groups loaded every one on the way and felt heavy (owner, on his TV). Leaving the groups (Right, OK)
 * loads the waiting one at once; when the groups close, nothing loads late.
 */
internal class SettledBrowse(private val scope: kotlinx.coroutines.CoroutineScope, private val browse: () -> (Category) -> Unit) {
    private var job: kotlinx.coroutines.Job? = null
    private var pending: Category? = null

    fun focus(category: Category) {
        pending = category
        job?.cancel()
        job = scope.launch { delay(SETTLE_MS); take()?.let(browse()) }
    }

    fun flush() {
        job?.cancel()
        take()?.let(browse())
    }

    private fun take(): Category? = pending.also { pending = null }

    companion object {
        const val SETTLE_MS = 300L
    }
}

@Composable
internal fun rememberSettledBrowse(onBrowse: (Category) -> Unit): SettledBrowse {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val latest by androidx.compose.runtime.rememberUpdatedState(onBrowse)
    return remember { SettledBrowse(scope) { latest } }
}

@Composable
private fun CategoriesRail(
    entries: List<RailEntry>, selected: Category, onRail: (RailEntry) -> Unit, onClose: () -> Unit, onBrowse: (Category) -> Unit,
    onHold: (Category) -> Unit, onMenu: (() -> Unit)? = null,
) {
    val counts = groupCountsShown()
    // Playlists as sections ([railTree]): OK on the open one closes it, and opens it again.
    val tree = entries.any { it is RailEntry.Header }
    var open by remember { androidx.compose.runtime.mutableStateOf(true) }
    val shown = if (open) entries else closeRailSection(entries)
    val first = remember { FocusRequester() }
    // Focus starts on the group the rail opened on; moving through the groups shows their channels.
    val openedOn = remember { selected }
    val selectedIndex = shown.indexOfFirst { it is RailEntry.Pick && it.category == openedOn }.coerceAtLeast(0)
    // Opens a few rows above its group; near the top it starts at the top (the "All playlists" title showed half cut off).
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (selectedIndex - 3).let { if (it <= 3) 0 else it })
    // Left keeps going (Reddit, Tokyotree): channel list, groups, then the other playlists at the end of the rail.
    val playlistsAt = shown.indexOfFirst { it is RailEntry.SwitchPlaylist }
    val playlistFocus = remember { FocusRequester() }
    var focusedAt by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val browse = rememberSettledBrowse(onBrowse)
    // Reddit (Djjubee): the groups loop as the channel list does ("Loop lists"): Up on the first goes to the last, Down on
    // the last to the first. The press itself only; a hold stops at the end.
    val graph = app.tiviate.ui.LocalGraph.current
    val topIndex = shown.indexOfFirst { !(it is RailEntry.Header && it.playlist == null) }
    val bottomIndex = shown.lastIndex
    val topFocus = remember { FocusRequester() }
    val bottomFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        repeat(10) {
            if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect
            delay(16)
        }
    }
    LazyColumn(
        state = state,
        modifier = Modifier
            .width(300.dp)
            .fillMaxHeight()
            // Full height, the right-hand corners rounded, a shade lighter than the channels beside it (as in the guide).
            .background(Tokens.Raised.copy(alpha = 0.98f * (1f - app.tiviate.ui.theme.ThemeState.transparency / 100f)), RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp))
            .padding(start = 12.dp, end = 12.dp) // its top space is inside the list, below: outside it cut the first ring flat
            .testTag("categories_rail")
            .onPreviewKeyEvent { e ->
                when {
                    e.type != KeyEventType.KeyDown -> false
                    e.key == Key.DirectionRight -> { browse.flush(); onClose(); true }
                    e.key == Key.DirectionUp && focusedAt == topIndex && bottomIndex > topIndex && topIndex >= 0 && e.nativeKeyEvent.repeatCount == 0 && graph.settings.latest.wrapLists -> {
                        scope.launch { state.scrollToItem(bottomIndex); focusSoon(bottomFocus) }
                        true
                    }
                    e.key == Key.DirectionDown && focusedAt == bottomIndex && bottomIndex > topIndex && topIndex >= 0 && e.nativeKeyEvent.repeatCount == 0 && graph.settings.latest.wrapLists -> {
                        scope.launch { state.scrollToItem(topIndex); focusSoon(topFocus) }
                        true
                    }
                    // A fresh press only: the held Left that opened the rail mustn't run on into the playlists.
                    e.key == Key.DirectionLeft && playlistsAt >= 0 && focusedAt < playlistsAt && e.nativeKeyEvent.repeatCount == 0 -> {
                        scope.launch { state.scrollToItem(playlistsAt); focusSoon(playlistFocus) }
                        true
                    }
                    // GitHub #198: one more Left (from the playlists, or the groups without them) opens the side menu.
                    e.key == Key.DirectionLeft && onMenu != null && e.nativeKeyEvent.repeatCount == 0 -> { browse.flush(); onMenu(); true }
                    else -> false
                }
            },
        verticalArrangement = Arrangement.spacedBy(3.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 24.dp, bottom = 8.dp),
    ) {
        // By its group, not its count: a sync changing the counts built every row again (report #501).
        itemsIndexed(shown, key = { i, e -> "$i-${if (e is RailEntry.Pick) e.category.hashCode() else e.hashCode()}" }) { i, entry ->
            if (entry is RailEntry.Header && entry.playlist == null) {
                Text(
                    t("All playlists"), modifier = Modifier.padding(start = 12.dp, top = 4.dp).testTag("rail_header_all"),
                    style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                )
                return@itemsIndexed
            }
            val label = when (entry) {
                RailEntry.Search -> t("Search")
                RailEntry.Sports -> t("Sports")
                RailEntry.Settings -> t("Settings")
                is RailEntry.SwitchPlaylist -> if (tree) entry.playlist.name else tf("Playlist: %s", entry.playlist.name)
                is RailEntry.Header -> entry.playlist!!.name
                is RailEntry.Pick -> entry.label
            }
            val icon = when (entry) {
                RailEntry.Search -> androidx.compose.material.icons.Icons.Rounded.Search
                RailEntry.Sports -> androidx.compose.material.icons.Icons.Rounded.SportsSoccer
                RailEntry.Settings -> androidx.compose.material.icons.Icons.Rounded.Settings
                is RailEntry.SwitchPlaylist, is RailEntry.Header -> androidx.compose.material.icons.Icons.Rounded.PlaylistPlay
                is RailEntry.Pick -> app.tiviate.ui.guide.groupIcon(entry.category)
            }
            val highlight = entry is RailEntry.Pick && entry.category == selected
            val count = (entry as? RailEntry.Pick)?.count?.takeIf { counts }
            // A section: ^ open, v closed (the others open by switching to them).
            val expand = when (entry) {
                is RailEntry.Header -> open
                is RailEntry.SwitchPlaylist -> if (tree) false else null
                else -> null
            }
            // A thin line before your own lists (Favorites, All channels, Recent…) end and the provider's groups begin, and before Settings.
            val firstProviderGroup = entry is RailEntry.Pick && entry.category is Category.Group &&
                (shown.getOrNull(i - 1) as? RailEntry.Pick)?.category?.let { it !is Category.Group } == true
            if (firstProviderGroup || entry == RailEntry.Settings) Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).height(1.dp).background(Tokens.Outline.copy(alpha = 0.6f)))
            FocusSurface(
                onClick = { browse.flush(); if (entry is RailEntry.Header) open = !open else onRail(entry) },
                onLongClick = (entry as? RailEntry.Pick)?.let { p -> { onHold(p.category) } },
                modifier = (if (i == selectedIndex) Modifier.focusRequester(first) else Modifier)
                    .then(if (i == playlistsAt) Modifier.focusRequester(playlistFocus) else Modifier)
                    .then(if (i == topIndex) Modifier.focusRequester(topFocus) else Modifier)
                    .then(if (i == bottomIndex) Modifier.focusRequester(bottomFocus) else Modifier)
                    .then(if (entry is RailEntry.SwitchPlaylist) Modifier.testTag("rail_playlist_${entry.playlist.id}") else Modifier)
                    .then(if (entry is RailEntry.Header) Modifier.testTag("rail_header_${entry.playlist?.id}") else Modifier)
                    // A section's lists sit a little in from its title.
                    .padding(start = if (tree && entry is RailEntry.Pick) 12.dp else 0.dp)
                    .fillMaxWidth()
                    .onFocusChanged { if (it.isFocused) { focusedAt = i; if (entry is RailEntry.Pick) browse.focus(entry.category) } },
                container = app.tiviate.ui.guide.groupRowColor(highlight),
                shape = Tokens.PillShape,
                scale = 1.02f,
            ) {
                app.tiviate.ui.guide.GroupRowContent(icon, label, highlight, count, expand)
            }
        }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

/** The panels over the video: the app's background, nearly solid (Settings → transparency still applies), so busy pictures don't show through the text. */
@Composable
private fun panelBackground() = Tokens.Background.copy(alpha = 0.95f * (1f - app.tiviate.ui.theme.ThemeState.transparency / 100f))

/** A clock after the name of a channel with an archive (catch-up), as on the guide's past programmes (report #149). */
/** Settings → Appearance → "Channel counts beside the groups" (Reddit, flchamp89: some want them gone). */
@Composable
internal fun groupCountsShown(): Boolean {
    val graph = app.tiviate.ui.LocalGraph.current
    val flow = remember(graph) { graph.settings.screenSettings.map { it.groupCounts }.distinctUntilChanged() }
    return flow.collectAsState(initial = true).value
}

@Composable
internal fun ArchiveMark(channel: ChannelEntity) {
    if (!app.tiviate.core.catchup.Catchup.supported(channel.catchupType, channel.catchupSource)) return
    androidx.tv.material3.Icon(
        androidx.compose.material.icons.Icons.Rounded.History, contentDescription = t("Catch-up"), tint = Tokens.TextSecondary,
        modifier = Modifier.size(16.dp).testTag("channel_archive"),
    )
}

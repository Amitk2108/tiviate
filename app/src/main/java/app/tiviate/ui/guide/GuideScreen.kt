package app.tiviate.ui.guide

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.PlayCircle
import app.tiviate.ui.player.backgroundWithHole
import app.tiviate.ui.player.VideoSlot
import android.text.format.DateUtils
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.tv.material3.Text
import app.tiviate.data.AppSettings
import app.tiviate.data.Category
import app.tiviate.data.DisplayMode
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.LocalScreenActive
import app.tiviate.ui.Screen
import app.tiviate.ui.components.KeyAction
import app.tiviate.ui.components.HoldStepper
import app.tiviate.ui.organise.ChannelSheet
import app.tiviate.ui.organise.SheetTarget
import app.tiviate.ui.components.LongPressDetector
import app.tiviate.ui.components.Clock
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.progressOf
import app.tiviate.ui.components.minutesLeft
import app.tiviate.ui.components.rememberNow
import app.tiviate.ui.player.VideoSurface
import app.tiviate.ui.player.categoryLabel
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.components.RemoteImage
import kotlinx.coroutines.launch
import app.tiviate.ui.t
import app.tiviate.ui.tf

@Composable
fun GuideScreen() {
    val settings by LocalGraph.current.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    GuideTextSize(settings) { GuideScreenBody() }
}

@Composable
private fun GuideScreenBody() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    val vm: GuideViewModel = viewModel(factory = GuideViewModel.factory(graph))
    val scope = rememberCoroutineScope()

    val ready by vm.ready.collectAsStateWithLifecycle()
    val category by vm.category.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val current by graph.player.current.collectAsStateWithLifecycle()
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    val reminders = remember(settings.reminders) { app.tiviate.data.Reminders.keys(settings) }
    val items = vm.channels.collectAsLazyPagingItems()

    val now = rememberNow(30_000)
    val state = remember { GuideState(System.currentTimeMillis()) }
    var tick by remember { mutableIntStateOf(0) } // bumps after every GuideState change
    var initialised by remember(category) { mutableStateOf(false) }
    LaunchedEffect(ready) { if (!ready) initialised = false }
    var details by remember { mutableStateOf<FocusBlock?>(null) }
    // Opened from the playing video: Back returns to it instead of asking to exit (GitHub #63).
    val backToVideo = remember { GuideLaunch.fromVideo }
    LaunchedEffect(Unit) { GuideLaunch.fromVideo = false }
    // Back from Movies & Series (opened from the menu) comes back to the menu, on Movies & Series (a viewer's email).
    var side by remember { mutableStateOf(if (GuideLaunch.menuOnLibrary) SideNav.RAIL else SideNav.GRID) }
    var railStart by remember { mutableStateOf(if (GuideLaunch.menuOnLibrary) RailItem.LIBRARY else RailItem.TV) }
    LaunchedEffect(Unit) { GuideLaunch.menuOnLibrary = false }
    LaunchedEffect(side) { if (side == SideNav.GRID) railStart = RailItem.TV }
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val showCatchup = rememberShowCatchup(playlist?.id, settings.showCatchupGroup)
    val archiveDays by remember(playlist?.id) { playlist?.id?.let { graph.db.channels().archiveDays(it) } ?: kotlinx.coroutines.flow.flowOf(0) }
        .collectAsStateWithLifecycle(0)
    LaunchedEffect(settings.epgPastDays, archiveDays) { state.pastDays = maxOf(settings.epgPastDays, archiveDays) }
    val libraryCount by remember(playlist?.id) { graph.library.shownCount(playlist?.id) }
        .collectAsStateWithLifecycle(0)
    // Profiles: a kids profile has no Movies & Series here; the side menu names who is watching.
    val kids by graph.profiles.kidsOn.collectAsStateWithLifecycle(false)
    val profileList by graph.profiles.observe().collectAsStateWithLifecycle(emptyList())
    val activeProfile = profileList.firstOrNull { it.id == settings.activeProfileId }
    val hasGuide by remember(playlist?.id) { playlist?.id?.let { graph.db.channels().hasGuide(it) } ?: kotlinx.coroutines.flow.flowOf(false) }
        .collectAsStateWithLifecycle(false)
    val leftPress = remember { LongPressDetector() }
    val okPress = remember { LongPressDetector() }
    // "This channel" (GitHub issue #5): the tabs above the guide (Up from the top row) and one channel's programmes.
    var tabsFocused by remember { mutableStateOf(false) }
    var listView by remember { mutableStateOf(false) }
    var listChannel by remember { mutableStateOf<app.tiviate.data.db.ChannelEntity?>(null) }
    var listIndex by remember { mutableIntStateOf(-1) }
    var archiveStart by remember { mutableStateOf(false) }
    val programmeList = rememberLazyListState()
    var sheet by remember { mutableStateOf<SheetTarget?>(null) }
    // GitHub #70: the side menu's playlist entry opens the playlists to choose from.
    var pickingPlaylist by remember { mutableStateOf(false) }
    val customGroups by vm.customGroups.collectAsStateWithLifecycle()
    FollowCustomGroup(category, customGroups) { vm.selectCategory(it) }
    val listState = rememberLazyListState()
    val gridFocus = remember { FocusRequester() }
    var browsing by remember { mutableStateOf<Category?>(null) }

    /** Leaving the groups column right after moving: show (and keep) the group the viewer stopped on. */
    fun commitBrowse() {
        val c = browsing ?: return
        browsing = null
        if (c != category) {
            vm.selectCategory(c)
            state.focusRow(0, emptyList())
            scope.launch { listState.scrollToItem(0) }
            tick++
        }
    }
    // Every start (first open, or back from the TV home screen) refreshes the guide and its preview.
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val logoPx = with(androidx.compose.ui.platform.LocalDensity.current) { 80.dp.roundToPx() }
    LaunchedEffect(playlist?.id) { playlist?.id?.let { vm.prefetchLogos(appContext, logoPx) } }
    LifecycleStartEffect(Unit) {
        vm.open()
        state.backToNow(System.currentTimeMillis(), (if (state.row < items.itemCount) items.peek(state.row) else null)?.epgRef?.let { vm.programmes[it] }.orEmpty())
        tick++
        onStopOrDispose { }
    }
    fun visibleRows() = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)

    fun channelAt(row: Int) = if (row in 0 until items.itemCount) items.peek(row) else null
    fun rowProgrammes(row: Int) = channelAt(row)?.epgRef?.let { vm.programmes[it] }.orEmpty()

    fun keepRowVisible() {
        val first = listState.firstVisibleItemIndex
        // Fully visible rows only: the last one on screen is usually cut off.
        val fullyVisible = listState.layoutInfo.visibleItemsInfo.count { it.offset + it.size <= listState.layoutInfo.viewportEndOffset }.coerceAtLeast(1)
        val target = when {
            state.row < first -> state.row
            state.row >= first + fullyVisible -> state.row - fullyVisible + 1
            else -> return
        }
        scope.launch { listState.scrollToItem(target.coerceAtLeast(0)) }
    }

    // An empty group (no favourites yet, Recent cleared, a group gone after a refresh) still gets the
    // focus, so the remote works: Left opens the groups, OK and Menu respond.
    val loadedEmpty = ready && items.itemCount == 0 &&
        items.loadState.refresh is androidx.paging.LoadState.NotLoading && items.loadState.append.endOfPaginationReached
    LaunchedEffect(loadedEmpty, category) {
        if (loadedEmpty && !initialised) {
            initialised = true
            if (side == SideNav.GRID) focusSoon(gridFocus)
        }
    }

    // Open on the playing channel with the programme on air focused.
    LaunchedEffect(ready, items.itemCount, category) {
        if (!ready || items.itemCount == 0 || initialised) return@LaunchedEffect
        val row = vm.initialRow.coerceIn(0, items.itemCount - 1)
        state.focusRow(row, rowProgrammes(row))
        listState.scrollToItem((row - 2).coerceAtLeast(0))
        initialised = true
        tick++
        if (side == SideNav.GRID) focusSoon(gridFocus) // while browsing groups the focus stays there
    }

    // Load programmes for the rows on screen and the window being shown. Keyed on the rows' guide
    // links too: after login the guide opens before its data arrives, and channels get linked later.
    val firstRow = listState.firstVisibleItemIndex
    val visibleRefs = (firstRow until minOf(firstRow + 12, items.itemCount)).mapNotNull { channelAt(it)?.epgRef }
    LaunchedEffect(tick, visibleRefs) {
        vm.ensureProgrammes(visibleRefs, state.viewStartMs, state.viewStartMs + state.windowMs)
    }

    // When the focused row's programmes arrive after the focus was set, snap onto the real programme.
    val focusedRowProgrammes = channelAt(state.row)?.epgRef?.let { vm.programmes[it] }
    LaunchedEffect(focusedRowProgrammes) {
        if (focusedRowProgrammes != null && state.focused?.programme == null && initialised) {
            state.focusRow(state.row, focusedRowProgrammes)
            tick++
        }
    }

    // A guide left open keeps up with the clock (until the viewer moves in time).
    LaunchedEffect(now) {
        if (initialised && state.keepUpWith(System.currentTimeMillis(), rowProgrammes(state.row))) tick++
    }

    // Holding Up/Down steps on its own, faster the longer it is held (same pace as the timeshift
    // panel). The remote's uneven repeats were what made a long scroll stutter. At the top the
    // hold just stops (a single Up there goes to the tabs, but a hold shouldn't jump into them).
    val guideHold = remember { HoldStepper { delta ->
        val rows = items.itemCount
        // An empty group (or the list still loading): nothing to step through (95 crash reports, 0.8.0).
        if (rows == 0 || (delta < 0 && state.row == 0)) return@HoldStepper
        state.keepUpWith(System.currentTimeMillis(), rowProgrammes(state.row))
        state.moveRow(delta, rows, rowProgrammes((state.row + delta).coerceIn(0, rows - 1)))
        keepRowVisible()
        tick++
    } }

    fun openSheet() {
        val pid = playlist?.id ?: return
        sheet = SheetTarget(channelAt(state.row)?.playlistId ?: pid, channelAt(state.row), category, state.focused?.programme?.title, state.focused?.programme?.startMs, state.focused?.programme?.stopMs)
    }

    /** OK on [block] of [channel]: what aired plays from the archive, fullscreen (true); otherwise the channel live. */
    fun okOn(channel: app.tiviate.data.db.ChannelEntity, block: FocusBlock?): Boolean {
        val nowMs = System.currentTimeMillis()
        // A programme that already aired plays from the channel's archive (catch-up), fullscreen.
        // (Also where the guide has no information: that half hour of the archive.)
        if (block != null && block.stopMs <= nowMs && !settings.alwaysExternalPlayer && vm.playCatchup(channel, block)) {
            nav.back()
            return true
        }
        // Other programmes play the channel live; a programme's description is in the long-OK menu.
        when {
            channel.stableKey == current?.stableKey -> nav.back() // already playing: go fullscreen, no reconnect
            settings.alwaysExternalPlayer -> app.tiviate.player.ExternalPlayer.open(activity ?: return false, channel.streamUrl, channel.name)
            else -> vm.tune(channel) // preview it here; a second OK goes fullscreen
        }
        return false
    }

    fun onOk() {
        val channel = channelAt(state.row) ?: return
        val block = state.focused
        val nowMs = System.currentTimeMillis()
        val live = block == null || (block.startMs <= nowMs && nowMs < block.stopMs)
        if (okOn(channel, block)) return
        if (!live) {
            state.backToNow(nowMs, rowProgrammes(state.row))
            tick++
        }
    }

    val listProgrammes = rememberChannelProgrammes(if (listView) listChannel else null, settings.epgPastDays, now, settings.catchupGuess)
    // The list starts on what is on now and keeps the selected programme in view.
    LaunchedEffect(listProgrammes) {
        if (listView && listIndex < 0 && listProgrammes.isNotEmpty()) {
            val onAir = onAirIndex(listProgrammes, System.currentTimeMillis())
            listIndex = if (archiveStart) (onAir - 1).coerceAtLeast(0) else onAir // the archive opens on what aired last
        }
    }
    LaunchedEffect(listIndex, listView) { if (listView && listIndex >= 0) runCatching { programmeList.animateScrollToItem((listIndex - 2).coerceAtLeast(0)) } /* report #156 */ }

    fun openList(channel: app.tiviate.data.db.ChannelEntity? = channelAt(state.row)) {
        listChannel = channel
        listIndex = -1
        listView = true
    }

    // Player options → Archive: straight to the playing channel's programmes.
    LaunchedEffect(Unit) {
        val key = GuideLaunch.archiveOf ?: return@LaunchedEffect
        GuideLaunch.archiveOf = null
        graph.player.current.value?.takeIf { it.stableKey == key }?.let { tabsFocused = false; archiveStart = true; openList(it) }
    }

    fun listSheet() {
        val p = listProgrammes.getOrNull(listIndex)
        val ch = listChannel ?: return
        sheet = SheetTarget(ch.playlistId, ch, category, p?.title, p?.startMs, p?.stopMs)
    }

    // The tabs above the guide and "This channel": Up and Down move, OK plays (what aired from the archive), long OK: menu.
    fun handleListKey(native: AndroidKeyEvent): Boolean {
        val code = native.keyCode
        if (!tabsFocused && (code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER)) {
            when (okPress.onKey(native)) {
                KeyAction.Short -> listProgrammes.getOrNull(listIndex)?.let { p -> listChannel?.let { okOn(it, FocusBlock(p.startMs, p.stopMs, p)) } }
                KeyAction.Long -> listSheet()
                KeyAction.None -> Unit
            }
            return true
        }
        if (native.action != AndroidKeyEvent.ACTION_DOWN) return false
        when (code) {
            AndroidKeyEvent.KEYCODE_DPAD_UP -> when {
                tabsFocused -> Unit
                listIndex <= 0 -> tabsFocused = true
                else -> listIndex--
            }
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> when {
                tabsFocused -> tabsFocused = false
                listIndex < listProgrammes.lastIndex -> listIndex++
            }
            AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> tabsFocused = false
            AndroidKeyEvent.KEYCODE_DPAD_LEFT -> if (tabsFocused) listView = false
            // The tabs sit above the top row: This channel is the one in the preview (GitHub issue #7), not that row's.
            AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> if (tabsFocused && !listView) openList(current ?: channelAt(state.row))
            AndroidKeyEvent.KEYCODE_MENU -> if (!tabsFocused) listSheet()
            AndroidKeyEvent.KEYCODE_GUIDE -> if (listView) nav.back() else openList()
            else -> return false
        }
        tick++
        return true
    }

    fun handleKey(native: AndroidKeyEvent): Boolean {
        if (tabsFocused || listView) return handleListKey(native)
        // Left on the programme on air opens the groups column; a long Left (or Left elsewhere) moves in time.
        if (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT) {
            if (!state.leftOpensGroups(System.currentTimeMillis())) {
                if (native.action == AndroidKeyEvent.ACTION_DOWN) {
                    state.moveTime(-1, rowProgrammes(state.row))
                    keepRowVisible()
                    tick++
                }
                return true
            }
            // "Left goes back to aired programmes" (Settings): on a channel with an archive, a long Left opens the groups.
            val toArchive = settings.leftToArchive &&
                channelAt(state.row)?.let { app.tiviate.core.catchup.Catchup.supported(app.tiviate.core.catchup.Catchup.effectiveType(it.catchupType, it.catchupSource, settings.catchupGuess), it.catchupSource) } == true
            val back = { state.moveTime(-1, rowProgrammes(state.row)); keepRowVisible(); tick++ }
            when (leftPress.onKey(native)) {
                KeyAction.Short -> if (toArchive) back() else { side = SideNav.GROUPS }
                KeyAction.Long -> if (toArchive) { side = SideNav.GROUPS } else back()
                KeyAction.None -> Unit
            }
            return true
        }
        // OK: preview / fullscreen / details; long OK: the channel and programme menu.
        if (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER || native.keyCode == AndroidKeyEvent.KEYCODE_ENTER) {
            when (okPress.onKey(native)) {
                KeyAction.Short -> onOk()
                KeyAction.Long -> openSheet()
                KeyAction.None -> Unit
            }
            return true
        }
        // Repeats of a held Up/Down are ignored: the hold below steps on its own (faster and
        // smoother than the remote's uneven repeats, which restarted the scroll each time).
        if (native.action == AndroidKeyEvent.ACTION_UP &&
            (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_UP || native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_DOWN)) {
            guideHold.stop()
            return true
        }
        if (native.action != AndroidKeyEvent.ACTION_DOWN) return false
        val rows = items.itemCount
        state.keepUpWith(System.currentTimeMillis(), rowProgrammes(state.row)) // Up/Down land on what is on now
        when (native.keyCode) {
            // Up on the top row: the tabs above the guide.
            // Up on the top row: the tabs above the guide (GitHub #5); a hold that reaches the top just stops there.
            AndroidKeyEvent.KEYCODE_DPAD_UP -> if (native.repeatCount == 0) { if (state.row == 0) tabsFocused = true else guideHold.start(-1, scope) }
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> if (native.repeatCount == 0) {
                // "Loop lists": Down on the last row goes back to the first (Up on the first stays the tabs' key, GitHub #5).
                if (settings.wrapLists && rows > 1 && state.row == rows - 1) {
                    state.focusRow(0, rowProgrammes(0))
                    scope.launch { listState.scrollToItem(0) }
                } else guideHold.start(+1, scope)
            }
            AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_PAGE_UP ->
                visibleRows().let { n -> state.moveRow(-n, rows, rowProgrammes((state.row - n).coerceAtLeast(0))) }
            AndroidKeyEvent.KEYCODE_CHANNEL_DOWN, AndroidKeyEvent.KEYCODE_PAGE_DOWN ->
                visibleRows().let { n -> state.moveRow(n, rows, rowProgrammes((state.row + n).coerceAtMost(rows - 1))) }
            AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> state.moveTime(+1, rowProgrammes(state.row))
            AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD, AndroidKeyEvent.KEYCODE_MEDIA_NEXT -> state.jumpHours(2, rowProgrammes(state.row))
            AndroidKeyEvent.KEYCODE_MEDIA_REWIND, AndroidKeyEvent.KEYCODE_MEDIA_PREVIOUS -> state.jumpHours(-2, rowProgrammes(state.row))
            AndroidKeyEvent.KEYCODE_MENU -> { openSheet(); return true }
            // The Guide key: this channel's programmes; again: back to the video.
            AndroidKeyEvent.KEYCODE_GUIDE -> { openList(); tick++; return true }
            else -> return false
        }
        keepRowVisible()
        tick++
        return true
    }

    // Back closes what is open; on the bare guide it leaves the app (after a second press unless turned off).
    var lastBackAt by remember { mutableStateOf(0L) }
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { kotlinx.coroutines.delay(2_000); toast = null } }
    BackHandler(enabled = LocalScreenActive.current) {
        when {
            sheet != null -> sheet = null
            pickingPlaylist -> pickingPlaylist = false
            details != null -> details = null
            side == SideNav.RAIL -> side = SideNav.GROUPS
            side == SideNav.GROUPS -> { commitBrowse(); side = SideNav.GRID }
            listView || tabsFocused -> { listView = false; tabsFocused = false; tick++ }
            // Moved back (or ahead) in time: Back returns to what is on now first.
            !state.followsNow -> { state.backToNow(System.currentTimeMillis(), rowProgrammes(state.row)); tick++ }
            backToVideo -> nav.back()
            // "Back in the TV guide returns to the channel" (Settings, GitHub #63): Back goes between the video and the guide.
            settings.guideBackToVideo && current != null -> nav.replaceAll(app.tiviate.ui.Screen.Player)
            !settings.confirmExit || System.currentTimeMillis() - lastBackAt < 2_000 -> activity?.finish()
            else -> {
                lastBackAt = System.currentTimeMillis()
                toast = t("Press Back again to exit")
            }
        }
    }
    LaunchedEffect(details, side, sheet) { if (details == null && sheet == null && side == SideNav.GRID && initialised) focusSoon(gridFocus) }
    // The group browsed to is saved once the groups column closes (not on every move).
    LaunchedEffect(side) { if (side == SideNav.GRID) vm.rememberGroup() }

    // Overlay mode: the guide sits over the full-screen video instead of next to a preview window.
    if (settings.guideOverlay) {
        VideoSlot(settings.displayModeFor(current?.let { "${it.playlistId}:${it.stableKey}" }), settings.zoomPercent, Modifier.fillMaxSize())
    }
    var previewRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    // The preview's bounds are on-screen; the guide column starts further right while the groups are open.
    var guideOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    // Moving through the groups shows that group's channels after a short pause (no OK needed).
    LaunchedEffect(browsing) {
        val c = browsing ?: return@LaunchedEffect
        kotlinx.coroutines.delay(300)
        if (c != category) {
            vm.selectCategory(c, save = false)
            state.focusRow(0, emptyList())
            listState.scrollToItem(0)
            tick++
        }
    }
    // The side menu and groups sit beside the guide and push it right, so the channels stay in view.
    Row(Modifier.fillMaxSize()) {
    if (side != SideNav.GRID) {
        Row(Modifier.fillMaxHeight().background(Tokens.Background)) {
            if (side == SideNav.RAIL) {
                NavRail(
                    onSearch = { side = SideNav.GRID; nav.push(Screen.Search) },
                    onTv = { side = SideNav.GROUPS },
                    onSettings = { side = SideNav.GRID; nav.push(Screen.Settings) },
                    onLibrary = if (libraryCount > 0 && !kids) ({ side = SideNav.GRID; GuideLaunch.menuOnLibrary = true; nav.push(Screen.Library) }) else null,
                    onRecordings = { side = SideNav.GRID; nav.push(Screen.Recordings) },
                    onSports = if (settings.showSports && (hasGuide || settings.sportsScores)) ({ side = SideNav.GRID; nav.push(Screen.Sports) }) else null,
                    onRadar = if (hasGuide && !kids) ({ side = SideNav.GRID; nav.push(Screen.Radar) }) else null,
                    playlistName = playlist?.name,
                    onPlaylists = if (playlists.count { it.enabled } > 1) ({ pickingPlaylist = true }) else null,
                    profileName = if (settings.profiles) activeProfile?.name ?: t("Profiles") else null,
                    onProfile = { graph.askProfile.value = true },
                    focusFirst = railStart,
                )
            }
            GroupsColumn(
                playlistName = playlist?.name,
                entries = remember(groups, playlists, playlist?.id, customGroups, settings.showAllChannels, settings.showFavoritesGroup, settings.showRecentGroup, settings.favoritesOnly, showCatchup, settings.playlistSections) {
                    groupEntries(groups, playlists, playlist?.id, customGroups, settings.showAllChannels, settings.showFavoritesGroup, settings.showRecentGroup, settings.favoritesOnly, showCatchup)
                        .let { if (settings.playlistSections) groupTree(it, playlists, playlist?.id) else it }
                },
                selected = category,
                onPick = { picked ->
                    browsing = null
                    side = SideNav.GRID
                    if (picked != category) {
                        vm.selectCategory(picked)
                        state.focusRow(0, emptyList())
                        scope.launch { listState.scrollToItem(0) }
                        tick++
                    }
                },
                onSwitch = { p -> browsing = null; side = SideNav.GRID; vm.switchPlaylist(p.id) },
                onLeft = { side = SideNav.RAIL },
                onRight = { commitBrowse(); side = SideNav.GRID },
                onBrowse = { browsing = it },
                onHold = { c -> playlist?.id?.let { sheet = SheetTarget(it, null, c) } },
                active = side == SideNav.GROUPS,
            )
        }
    }
    Column(
        Modifier.weight(1f).fillMaxHeight()
            .onGloballyPositioned { guideOrigin = it.positionInRoot() }
            .then(
                if (settings.guideOverlay) Modifier.background(Tokens.Background.copy(alpha = 0.82f))
                else Modifier.backgroundWithHole(Tokens.Background, { previewRect?.translate(-guideOrigin) }, cornerRadius = 10.dp),
            )
            .testTag("guide_screen"),
    ) {
        // Top: live preview of the playing channel and details of the focused programme.
        // "Smaller video preview in the TV guide" leaves more rows of the guide in view (Reddit, 5 Dec 2026).
        val top = if (settings.guideSmallPreview) 0.25f else 0.4f
        Row(Modifier.fillMaxWidth().weight(top).padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, top = 24.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            if (!settings.guideOverlay) Box(Modifier.fillMaxHeight().aspectRatio(16f / 9f).testTag("guide_preview"), contentAlignment = Alignment.Center) {
                val playback by graph.player.engine.state.collectAsStateWithLifecycle()
                VideoSlot(DisplayMode.FIT, 100, Modifier.fillMaxSize(), onBounds = { previewRect = it })
                when {
                    // Nothing playing yet: a play sign until the viewer picks a channel.
                    playback.channelKey == null -> androidx.tv.material3.Icon(
                        androidx.compose.material.icons.Icons.Rounded.PlayCircle, contentDescription = null,
                        tint = Tokens.TextSecondary, modifier = Modifier.size(56.dp),
                    )
                    playback.issue != null -> Text(t(playback.issue!!.title), modifier = Modifier.padding(16.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    playback.isBuffering -> app.tiviate.ui.components.Spinner(32.dp)
                }
                // Discussion #107: the playing channel's picture quality, as the info bar shows it.
                if (playback.videoHeight > 0 && playback.issue == null) {
                    Text(
                        app.tiviate.ui.player.resolutionLabel(playback.videoHeight),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Tokens.Scrim, Tokens.SmallShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp).testTag("guide_preview_quality"),
                        style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                    )
                }
            }
            val focusedChannel = withTick(tick) { if (listView) listChannel else channelAt(state.row) }
            withTick(tick) {
                val listed = listProgrammes.getOrNull(listIndex)?.takeIf { listView }
                FocusDetails(listed?.let { FocusBlock(it.startMs, it.stopMs, it) } ?: state.focused.takeIf { !listView }, focusedChannel?.name, now, Modifier.weight(1f), description = !settings.guideSmallPreview)
            }
            Clock(TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Medium))
        }

        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f - top).padding(horizontal = 12.dp)
                // One holder takes the keys for the grid and "This channel" alike (the guide's own key handling).
                .focusRequester(gridFocus).focusable().onKeyEvent { handleKey(it.nativeKeyEvent) },
        ) {
            val stripWidth = maxWidth - GUIDE_CHANNEL_WIDTH
            val viewStart = withTick(tick) { state.viewStartMs }
            Column(Modifier.fillMaxSize()) {
                // Clicks (an air mouse, a tablet): a tab does what Left and Right do on the tabs; a programme is picked, a second click is OK.
                GuideTabs(listView, tabsFocused) { list ->
                    if (!list) listView = false else if (!listView) openList(current ?: channelAt(state.row))
                    tabsFocused = false
                    tick++
                }
                if (listView) {
                    ChannelProgrammes(listChannel, listProgrammes, now, listIndex.takeIf { !tabsFocused }, programmeList, guessCatchup = settings.catchupGuess, modifier = Modifier.fillMaxSize()) { p ->
                        val i = listProgrammes.indexOf(p)
                        if (i == listIndex && !tabsFocused) listChannel?.let { okOn(it, FocusBlock(p.startMs, p.stopMs, p)) } else listIndex = i
                        tabsFocused = false
                        tick++
                    }
                    return@Column
                }
                GuideHeader(viewStart, state.windowMs, state.slotMs, stripWidth, dayLabel(viewStart, now) + "  ·  " + categoryLabel(category))
                // Touch screens (a tablet held sideways) and pointers (an air mouse on a TV box, TOX3 report #70; TVs once
                // ignored them): drag sideways through time, up and down through channels; a click picks, a second plays.
                val stripPx = with(androidx.compose.ui.platform.LocalDensity.current) { stripWidth.toPx() }
                val channelPx = with(androidx.compose.ui.platform.LocalDensity.current) { GUIDE_CHANNEL_WIDTH.toPx() }
                Box(
                    Modifier.fillMaxSize().then(
                        Modifier.pointerInput(stripPx) {
                            var pending = 0f
                            detectHorizontalDragGestures(onDragEnd = { pending = 0f }) { change, dx ->
                                change.consume()
                                pending += dx
                                val ms = (-pending / stripPx * state.windowMs).toLong()
                                if (kotlin.math.abs(ms) >= 2 * 60_000L) { // a redraw per 2 minutes, not per frame
                                    pending = 0f
                                    state.panBy(ms)
                                    tick++
                                }
                            }
                        },
                    ),
                ) {
                    // Read once here: rows that are not focused get the same inputs as before and skip redrawing.
                    val focusedRow = withTick(tick) { state.row }
                    val focusedBlock = withTick(tick) { state.focused }
                    val windowMs = state.windowMs
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                    val rowHeight = wholeRowHeight(maxHeight, usual = guideRowHeight(guideScale(settings)), smallest = 48.dp * guideScale(settings).coerceAtLeast(1f))
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(count = items.itemCount, key = { i -> channelAt(i)?.id ?: -i.toLong() - 1 }, contentType = { "row" }) { i ->
                            val channel = items[i]
                            val isFocusedRow = i == focusedRow
                            val rowList = channel?.epgRef?.let { vm.programmes[it] }.orEmpty()
                            val empty = remember(rowList, viewStart, windowMs) { state.emptyBlocks(rowList, viewStart, viewStart + windowMs) }
                            Box(
                                Modifier.pointerInput(i, viewStart, rowList) {
                                    // A tap selects the programme under the finger; tapping it again plays (like OK).
                                    detectTapGestures { pos ->
                                        val at = viewStart + ((pos.x - channelPx).coerceAtLeast(0f) / stripPx * windowMs).toLong()
                                        val block = state.blockAt(rowList, at)
                                        tabsFocused = false
                                        if (i == state.row && state.focused == block) onOk() else { state.tapAt(i, at, rowList); tick++ }
                                    }
                                },
                            ) {
                            GuideRow(
                                channel = channel,
                                programmes = rowList,
                                emptyBlocks = empty,
                                viewStartMs = viewStart,
                                windowMs = state.windowMs,
                                nowMs = now,
                                stripWidth = stripWidth,
                                isPlaying = channel != null && channel.stableKey == current?.stableKey,
                                showNumber = settings.showChannelNumbers,
                                focused = if (isFocusedRow) focusedBlock else null,
                                highlight = settings.guideHighlight,
                                reminders = reminders,
                                guessCatchup = settings.catchupGuess,
                                number = if (app.tiviate.data.numbersFromOne(category, settings.numberEachGroup, settings.numberFavorites)) i + 1 else null,
                                rowHeight = rowHeight,
                            )
                            }
                        }
                    }
                    }
                    NowLine(viewStart, state.windowMs, now, stripWidth)
                }
            }
        }
    }
    }
    details?.let { ProgrammeDetailsDialog(it) { details = null } }
    if (pickingPlaylist) {
        app.tiviate.ui.player.ChoiceDialog(
            t("Playlists"),
            playlists.filter { it.enabled }.map { p ->
                app.tiviate.ui.player.Choice(p.name, p.id == playlist?.id) {
                    pickingPlaylist = false
                    side = SideNav.GRID
                    if (p.id != playlist?.id) { browsing = null; vm.switchPlaylist(p.id) }
                }
            },
            tag = "playlist_picker", onDismiss = { pickingPlaylist = false },
        )
    }
    sheet?.let { t ->
        ChannelSheet(
            t, onClose = { sheet = null }, onDescription = state.focused?.let { b -> { details = b } }, onMessage = { toast = it },
            // Any channel's programmes as a list (GitHub issue #7).
            onProgrammes = t.channel?.let { c -> { tabsFocused = false; openList(c) } },
        )
    }
    toast?.let { app.tiviate.ui.player.Toast(it) }
}

/** Reads a value while depending on [tick], so the composable refreshes after GuideState changes. */
@Composable
private inline fun <T> withTick(@Suppress("UNUSED_PARAMETER") tick: Int, block: () -> T): T = block()

internal fun dayLabel(ms: Long, now: Long): String = when {
    DateUtils.isToday(ms) -> t("Today")
    DateUtils.isToday(ms - DateUtils.DAY_IN_MILLIS) -> t("Tomorrow")
    DateUtils.isToday(ms + DateUtils.DAY_IN_MILLIS) -> t("Yesterday")
    else -> java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(java.util.Date(ms))
}

@Composable
/** [description]: off beside the smaller preview, where not even one line of it fits. */
private fun FocusDetails(block: FocusBlock?, channelName: String?, now: Long, modifier: Modifier, description: Boolean = true) {
    val p = block?.programme
    Row(modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            channelName?.let { Text(it, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold)) }
            Text(p?.title ?: t("No programme information"), maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            if (block != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${formatTime(block.startMs)} – ${formatTime(block.stopMs)}" + (p?.episode?.let { "  ·  $it" } ?: ""), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                    if (p?.isNew == true) app.tiviate.ui.components.NewBadge()
                }
                if (block.startMs <= now && now < block.stopMs) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProgressLine(progressOf(block.startMs, block.stopMs, now), Modifier.weight(1f))
                        Text(tf("%d min left", minutesLeft(block.stopMs, now)), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    }
                }
            }
            p?.description?.takeIf { description }?.let { Text(it, maxLines = 4, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize)) }
        }
        // GitHub #97: whole, not cropped: a portrait poster cut to 16:9 showed only its middle. GitHub #102: as tall as the
        // video beside it at most, so with the smaller preview the picture isn't bigger than the video.
        p?.iconUrl?.let { url ->
            RemoteImage(
                url, contentScale = ContentScale.Fit,
                modifier = Modifier.widthIn(max = 240.dp).fillMaxHeight().aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
                    .background(Tokens.Raised, Tokens.SmallShape).testTag("guide_programme_icon"),
            )
        }
    }
}

@Composable
private fun ProgrammeDetailsDialog(block: FocusBlock, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    Box(Modifier.fillMaxSize().background(Tokens.Scrim).testTag("programme_details"), contentAlignment = Alignment.Center) {
        Column(Modifier.width(620.dp).background(Tokens.Surface, Tokens.Shape).padding(28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val p = block.programme
            p?.iconUrl?.let { RemoteImage(it, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(240.dp).background(Tokens.Raised, Tokens.SmallShape)) }
            Text(p?.title ?: t("No programme information"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${formatTime(block.startMs)} – ${formatTime(block.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                if (p?.isNew == true) app.tiviate.ui.components.NewBadge()
            }
            p?.description?.let { Text(it, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize)) }
            FocusSurface(onClick = onClose, modifier = Modifier.focusRequester(first), container = Tokens.Raised) {
                Text(t("Close"), modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

/** A one-shot request from the player: open the guide on this channel's archive ("This channel", what aired last). */
object GuideLaunch {
    var archiveOf: String? = null
    /** The guide was opened from the playing video (not by backing out of it): Back returns there. */
    var fromVideo = false

    /** Movies & Series was opened from the side menu: coming back opens the menu on it. */
    var menuOnLibrary = false
}

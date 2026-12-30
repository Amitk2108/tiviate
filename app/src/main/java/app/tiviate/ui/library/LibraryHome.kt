package app.tiviate.ui.library

import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.sp
import app.tiviate.ui.components.ListFocusRoom
import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.components.FocusRoom
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.core.xtream.XtreamDetails
import app.tiviate.data.AppSettings
import app.tiviate.data.LibraryRepository
import app.tiviate.data.MetaRepository
import app.tiviate.data.Resume
import app.tiviate.core.meta.Kind
import androidx.compose.runtime.produceState
import app.tiviate.data.db.MovieEntity
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.VodSort
import app.tiviate.data.db.WatchProgressEntity
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.RemoteImage
import app.tiviate.ui.phone.PhoneBottomBar
import app.tiviate.ui.phone.PhoneTab
import app.tiviate.ui.player.Choice
import app.tiviate.ui.player.ChoiceDialog
import app.tiviate.ui.player.clock
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** The Movies or the Series tab, kept between visits; the phone's Movies and Series buttons pick it. */
object LibraryTab {
    var series by mutableStateOf(false)
}

/**
 * Movies & Series home: a large picture of one title at the top (it follows the highlighted poster; until then it
 * turns through recent titles), then rows: Continue watching, Recently added, My list, Favorites and one per group.
 * Typing a search shows the matching posters instead.
 */
@Composable
fun LibraryScreen() {
    val graph = LocalGraph.current
    val tv = LocalFormFactor.current == FormFactor.TV
    val phone = !tv && LocalFormFactor.current == FormFactor.PHONE
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    // The playlist in use, or the one beside it with the films (Reddit, n8th8n).
    val shownPid by remember(settings.activePlaylistId) { graph.library.libraryPlaylist(settings.activePlaylistId) }.collectAsStateWithLifecycle(-1L)
    // -1: not looked up yet; null: no playlist has films, so the one in use (its tabs say they're empty, and why).
    val pid = (if (shownPid == -1L) return else shownPid) ?: settings.activePlaylistId ?: return
    var seriesTab by LibraryTab::series
    // My list's own tab: its titles and Continue watching only, nothing asked of the provider; Movies and Series show all.
    // Each visit opens on it when My list has titles (back from a title, the tab stays as it was).
    val listed by remember(pid) { graph.library.marks(pid, LibraryRepository.MY_LIST) }.collectAsStateWithLifecycle(null)
    var savedChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(listed != null) { if (savedChoice == null && listed != null) savedChoice = listed!!.isNotEmpty() }
    val hasList = !phone && listed?.isNotEmpty() == true
    val savedTab = hasList && savedChoice == true
    var searchBusy by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val search = query.trim()
    var heroImage by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    // Once My list is known: its tab, when there, comes before Movies and takes the first focus.
    LaunchedEffect(listed != null) { if (listed != null) focusSoon(first) }
    // TV: Left from the rows or the Movies tab opens the groups beside the menu (like Live TV); closing it goes back there.
    var drawer by remember { mutableStateOf(false) }
    var drawerUsed by remember { mutableStateOf(false) }
    var drawerFromTabs by remember { mutableStateOf(false) }
    val rowsFocus = remember { FocusRequester() }
    LaunchedEffect(drawer) { if (!drawer && drawerUsed) focusSoon(if (drawerFromTabs) first else rowsFocus) }
    fun openDrawer(fromTabs: Boolean) { drawer = true; drawerUsed = true; drawerFromTabs = fromTabs }
    // Hold OK on a Continue watching card: its menu; closing it goes back to the rows.
    var holding by remember { mutableStateOf<Resume?>(null) }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(holding) { if (holding == null && held) focusSoon(rowsFocus) }
    var removing by remember { mutableStateOf<String?>(null) } // the card taken off, until it has gone
    // Trakt and Simkl: their watchlists and what was watched elsewhere, looked at again (one small call when unchanged).
    LaunchedEffect(Unit) { graph.appScope.launch { graph.trackers.pull() } }

    Box(Modifier.fillMaxSize().testTag("library_screen")) {
        // The highlighted title's picture, behind the top of the screen, fading into the background.
        if (!phone && search.isEmpty()) {
            Crossfade(heroImage, animationSpec = if (ThemeState.animations) tween(450) else snap(), label = "hero") { image ->
                if (image != null) {
                    // New look: the picture and its darkening fade out together at the bottom, so the screen's backdrop
                    // shows through below (fading to a flat colour left a hard line where the backdrop began).
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeight(0.62f)
                            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                drawRect(Brush.verticalGradient(0.45f to Color.Black, 1f to Color.Transparent), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
                            },
                    ) {
                        RemoteImage(image, Modifier.fillMaxSize().testTag("library_hero_image"))
                        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Tokens.Background, 0.38f to Tokens.Background.copy(alpha = 0.85f), 1f to Tokens.Background.copy(alpha = 0.15f))))
                    }
                }
            }
        }
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).padding(horizontal = Tokens.SafeMargin).padding(top = Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!phone) {
                        Box(Modifier.size(46.dp).background(Tokens.Cyan.copy(alpha = 0.16f), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                            androidx.tv.material3.Icon(Icons.Rounded.Movie, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(24.dp))
                        }
                        Text(t("Movies & Series"), modifier = Modifier.padding(start = 4.dp, end = 12.dp), style = AppTextStyle(color = Tokens.Text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp))
                    }
                    // Left on the first tab led nowhere (a viewer's email): it opens the groups and the menu too.
                    val leftOpens = if (tv) Modifier.onPreviewKeyEvent { e ->
                        (e.type == KeyEventType.KeyDown && e.key == Key.DirectionLeft).also { if (it) openDrawer(fromTabs = true) }
                    } else Modifier
                    // Phones: the bottom bar's Movies and Series tabs pick the tab; the page says which it is.
                    if (phone) Text(if (seriesTab) t("Series") else t("Movies"), modifier = Modifier.padding(top = 4.dp), style = AppTextStyle(color = Tokens.Text, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp))
                    // New look: the tabs in one segmented switch.
                    else Row(
                        Modifier.background(Tokens.Surface.copy(alpha = 0.6f), Tokens.PillShape).border(1.dp, Tokens.TileEdge, Tokens.PillShape).padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasList) Chip(t("My list"), savedTab, "library_tab_mylist", Modifier.focusRequester(first).then(leftOpens)) { savedChoice = true }
                        Chip(t("Movies"), !savedTab && !seriesTab, "library_tab_movies", if (hasList) Modifier else Modifier.focusRequester(first).then(leftOpens)) { savedChoice = false; seriesTab = false }
                        Chip(t("Series"), !savedTab && seriesTab, "library_tab_series") { savedChoice = false; seriesTab = true }
                    }
                    if (!phone) {
                        Box(Modifier.weight(1f))
                        Box(Modifier.width(300.dp)) { SearchField(query, searchBusy && search.isNotEmpty()) { query = it } }
                    }
                }
                if (phone) SearchField(query, searchBusy && search.isNotEmpty()) { query = it }
                // Reddit (pruebasa, Xiaomi Pad 5): the groups menu opens with the remote's Left only, so on a touch screen
                // "Manage groups" was out of reach. A button here instead.
                if (!tv && !savedTab && search.isEmpty()) {
                    val nav = app.tiviate.ui.LocalNavigator.current
                    // GitHub #201 (djjuniord-boop): another playlist's films meant going to Live TV to switch and coming back.
                    // The playlist chip, as on Live TV, when two playlists or more have films or series; it lists only those.
                    val withTitles by remember { graph.library.libraryPlaylists() }.collectAsStateWithLifecycle(emptyList())
                    var pickingPlaylist by remember { mutableStateOf(false) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (withTitles.size > 1) app.tiviate.ui.phone.PlaylistSwitcher(withTitles.firstOrNull { it.id == pid }?.name ?: t("Playlists")) { pickingPlaylist = true }
                        Chip(t("Manage groups"), false, "library_manage_groups_touch") { nav.push(app.tiviate.ui.Screen.ManageLibraryGroups(pid, seriesTab)) }
                    }
                    if (pickingPlaylist) app.tiviate.ui.phone.PlaylistPicker(withTitles, pid, { p ->
                        val use = { graph.appScope.launch { graph.settings.update { it.copy(activePlaylistId = p.id, lastChannelKey = null, lastGroup = null) } }; Unit }
                        if (!graph.player.needsPlaylistPin(p.id, use)) use()
                    }) { pickingPlaylist = false }
                }
                if (search.isNotEmpty()) {
                    LibraryGrid(pid, seriesTab, all = true, category = null, search = search, sort = VodSort.PROVIDER, modifier = Modifier.weight(1f), onSearching = { searchBusy = it })
                } else {
                    HomeRows(
                        pid, seriesTab, saved = savedTab, onHeroImage = { heroImage = it }, modifier = Modifier.weight(1f), rowsFocus = rowsFocus,
                        onLeft = if (tv) ({ openDrawer(fromTabs = false) }) else null,
                        onResumeHold = { holding = it; held = true },
                        removing = removing, onRemoved = { removing = null },
                    )
                }
            }
            if (phone) PhoneBottomBar(if (seriesTab) PhoneTab.SERIES else PhoneTab.LIBRARY)
        }
        if (drawer) LibraryDrawer(pid, seriesTab) { drawer = false }
        holding?.let { ResumeMenu(it, onRemove = { removing = it.progress.itemKey }) { holding = null } }
    }
}

/** A Continue watching card's menu: take it off the row (watching it again brings it back). */
@Composable
private fun ResumeMenu(card: Resume, onRemove: () -> Unit, onClose: () -> Unit) {
    val graph = LocalGraph.current
    androidx.activity.compose.BackHandler(onBack = onClose)
    // The rows behind stay out of reach while it is open.
    Box(Modifier.focusProperties { onExit = { cancelFocusChange() } }.focusGroup()) {
        ChoiceDialog(
            card.next?.title ?: card.progress.title,
            listOf(Choice(t("Remove from Continue watching"), false) {
                onRemove()
                graph.appScope.launch { graph.library.removeFromContinueWatching(card.progress) }
                onClose()
            }),
            tag = "library_resume_menu", onDismiss = onClose,
        )
    }
}

/** The groups of the Movies or the Series tab, from the left edge (TV); OK opens one. */
@Composable
private fun LibraryDrawer(pid: Long, series: Boolean, onClose: () -> Unit) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val vod = graph.db.vod()
    val categories by remember(pid, series) { if (series) vod.seriesCategories(pid) else vod.movieCategories(pid) }.collectAsStateWithLifecycle(emptyList())
    val first = remember { FocusRequester() }
    LaunchedEffect(categories.isNotEmpty()) { focusSoon(first) }
    androidx.activity.compose.BackHandler(onBack = onClose)
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    val hasGuide by remember(pid) { graph.db.channels().hasGuide(pid) }.collectAsStateWithLifecycle(false)
    val profiles by graph.profiles.observe().collectAsStateWithLifecycle(emptyList())
    fun go(screen: Screen) { onClose(); nav.push(screen) }
    @Composable
    fun Entry(label: String, count: Int?, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
        FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth().testTag(tag), container = Color.Transparent, shape = Tokens.SmallShape, scale = 1.02f) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                count?.takeIf { settings.groupCounts }?.let { Text("$it", style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Tokens.Scrim)) {
        Row(Modifier.fillMaxHeight()) {
        // The menu beside the groups, as in the TV guide: TV, Search and Settings are one Left away (a viewer's email).
        app.tiviate.ui.guide.NavRail(
            onSearch = { go(Screen.Search) },
            onTv = {
                onClose()
                app.tiviate.ui.guide.GuideLaunch.menuOnLibrary = false // straight to the guide, not to its menu
                nav.back()
                if (nav.current != Screen.Guide) nav.push(Screen.Guide)
            },
            onSettings = { go(Screen.Settings) },
            onLibrary = onClose,
            onRecordings = { go(Screen.Recordings) },
            onSports = if (settings.showSports && (hasGuide || settings.sports.sportsScores)) ({ go(Screen.Sports) }) else null,
            onRadar = if (settings.showRadar && hasGuide) ({ go(Screen.Radar) }) else null,
            onAssistant = if (settings.assistantShown) ({ go(Screen.Assistant) }) else null,
            profileName = if (settings.profiles) profiles.firstOrNull { it.id == settings.activeProfileId }?.name ?: t("Profiles") else null,
            onProfile = { graph.askProfile.value = true },
            here = app.tiviate.ui.guide.RailItem.LIBRARY, focusFirst = null,
            onRight = { runCatching { first.requestFocus() } },
            order = settings.menuEntries, hidden = settings.hiddenMenuEntries,
        )
        Column(
            Modifier.fillMaxHeight().width(360.dp).background(Tokens.Surface)
                .padding(horizontal = 16.dp, vertical = Tokens.SafeMargin)
                // Left goes to the menu; Right (or Back) closes; focus stays in here otherwise.
                .focusProperties {
                    onExit = {
                        when (requestedFocusDirection) {
                            FocusDirection.Left -> Unit
                            FocusDirection.Right -> { cancelFocusChange(); onClose() }
                            else -> cancelFocusChange()
                        }
                    }
                }
                .focusGroup()
                .testTag("library_drawer"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (series) t("Series") else t("Movies"), modifier = Modifier.padding(horizontal = 14.dp), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
                item(key = "manage") {
                    Entry(t("Manage groups"), null, "library_drawer_manage") { onClose(); nav.push(Screen.ManageLibraryGroups(pid, series)) }
                }
                if (!series) item(key = "recent") {
                    Entry(t("Recently added"), null, "library_drawer_recent", Modifier.focusRequester(first)) {
                        onClose(); nav.push(Screen.LibraryAll(series = false, category = null, all = true, newest = true))
                    }
                }
                itemsIndexed(categories, key = { _, c -> "c:" + c.name }) { i, c ->
                    Entry(c.name ?: t("Other"), c.count, "library_drawer_$i", if (series && i == 0) Modifier.focusRequester(first) else Modifier) {
                        onClose(); nav.push(Screen.LibraryAll(series = series, category = c.name, all = false))
                    }
                }
            }
        }
        }
    }
}

/** A watchlist's titles looked up in the playlist: one small database question each. */
private const val WATCHLIST_LOOKUPS = 200

/** The hero and the rows of the Movies or the Series tab. */
@Composable
private fun HomeRows(
    pid: Long, series: Boolean, onHeroImage: (String?) -> Unit, modifier: Modifier,
    /** The My list tab: Continue watching and My list's films and series, from the database only. */
    saved: Boolean = false,
    rowsFocus: FocusRequester = remember { FocusRequester() },
    /** Left past the first poster of a row (TV: opens the groups). */
    onLeft: (() -> Unit)? = null,
    onResumeHold: (Resume) -> Unit,
    /** The Continue watching card being taken off; [onRemoved] once it has gone from the row. */
    removing: String? = null,
    onRemoved: () -> Unit = {},
) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val phone = LocalFormFactor.current == FormFactor.PHONE
    val vod = graph.db.vod()
    val resume by remember(pid) { graph.library.continueWatching(pid) }.collectAsStateWithLifecycle(emptyList())
    val recent by remember(pid, series, saved) { if (series || saved) flowOf(emptyList()) else vod.recentMovies(pid, 20) }.collectAsStateWithLifecycle(emptyList())
    val myList by remember(pid, series) { if (series) vod.markedSeries(pid, LibraryRepository.MY_LIST) else vod.markedMovies(pid, LibraryRepository.MY_LIST) }.collectAsStateWithLifecycle(emptyList())
    // The My list tab: its films and its series, each in a row.
    val savedMovies by remember(pid, saved) { if (saved) vod.markedMovies(pid, LibraryRepository.MY_LIST) else flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val savedSeries by remember(pid, saved) { if (saved) vod.markedSeries(pid, LibraryRepository.MY_LIST) else flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val favorites by remember(pid, series, saved) { if (saved) flowOf(emptyList()) else if (series) vod.markedSeries(pid, LibraryRepository.FAVORITE) else vod.markedMovies(pid, LibraryRepository.FAVORITE) }.collectAsStateWithLifecycle(emptyList())
    val categories by remember(pid, series) { if (series) vod.seriesCategories(pid) else vod.movieCategories(pid) }.collectAsStateWithLifecycle(null)
    val heroSeries by remember(pid, series) { if (series) vod.heroSeries(pid, 6) else flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val newEpisodes by remember(pid) { newEpisodesOf(graph, pid) }.collectAsStateWithLifecycle(emptyList())
    val resumeHere = remember(resume, series, saved) { if (saved) resume else resume.filter { (it.progress.seriesId != null) == series } }
    // With a TMDB key: today's most watched that this playlist has, and more like the title watched last (not on My list's tab).
    val services by remember { graph.meta.services }.collectAsStateWithLifecycle(emptySet())
    val online = !saved && MetaRepository.Service.TMDB in services
    val kind = if (series) Kind.TV else Kind.MOVIE
    val top10 by produceState(emptyList<Any>(), pid, series, online) {
        value = if (online) graph.library.findInLibrary(pid, graph.meta.trending().filter { it.kind == kind }).take(10) else emptyList()
    }
    val lastWatched = resumeHere.firstOrNull()?.progress
    val because by produceState<Pair<String, List<Any>>?>(null, pid, series, online, lastWatched?.itemKey) {
        value = null
        val w = lastWatched ?: return@produceState
        if (!online) return@produceState
        val name = if (w.seriesId != null) vod.seriesItem(pid, w.seriesId)?.name else w.title
        val info = name?.let { graph.meta.titleInfo(kind, it, null) } ?: return@produceState
        val found = graph.library.findInLibrary(pid, info.recommendations)
        if (found.isNotEmpty()) value = name to found
    }
    // A connected Trakt or Simkl account: its watchlist's titles that this playlist has (not on My list's tab).
    val trackerStates by remember { graph.trackers.states }.collectAsStateWithLifecycle(emptyMap())
    val watchlists by produceState(emptyList<Pair<app.tiviate.data.Tracker, List<Any>>>(), pid, series, saved, trackerStates) {
        value = if (saved) emptyList() else trackerStates.entries.sortedBy { it.key }.mapNotNull { (tracker, state) ->
            val wanted = state.watchlist.filter { it.show == series }.map { app.tiviate.core.meta.TmdbTitle(it.tmdb ?: 0, kind, it.title, it.year) }
            graph.library.findInLibrary(pid, wanted, limit = WATCHLIST_LOOKUPS).takeIf { it.isNotEmpty() }?.let { tracker to it }
        }
    }

    // The hero: the highlighted title; until one is highlighted, recent titles in turn (every 8 s, not without animations).
    var highlighted by remember(series, saved) { mutableStateOf<Any?>(null) }
    val pool: List<Any> = if (saved) (savedSeries.filter { it.backdrop != null } + savedMovies).take(6) else if (series) heroSeries else recent.take(6)
    var turn by remember(series, saved) { mutableIntStateOf(0) }
    LaunchedEffect(pool.size, highlighted == null, ThemeState.animations) {
        if (highlighted != null || pool.size < 2 || !ThemeState.animations) return@LaunchedEffect
        while (true) { delay(8_000); turn++ }
    }
    val shown = highlighted ?: pool.getOrNull(turn % pool.size.coerceAtLeast(1))
    val filmDetails = remember(pid, saved) { mutableStateMapOf<Long, XtreamDetails>() }
    val shownFilm = (shown as? MovieEntity)?.streamId
    LaunchedEffect(shownFilm, saved) {
        val id = shownFilm ?: return@LaunchedEffect
        if (id in filmDetails) return@LaunchedEffect
        delay(300) // only the title the viewer stops on
        val playlist = graph.playlists.get(pid) ?: return@LaunchedEffect
        filmDetails[id] = graph.library.movieDetails(playlist, id, offline = saved)
    }
    val image = when (shown) {
        is MovieEntity -> filmDetails[shown.streamId]?.backdrop
        is SeriesEntity -> shown.backdrop
        else -> null
    }
    LaunchedEffect(image) { onHeroImage(image) }
    val highlight = { item: Any -> highlighted = item }

    // Up from a row whose row above has scrolled away went to the hero's Watch now (Sam): the row above instead.
    val listState = rememberLazyListState()
    // Rows that come late (Continue watching's next episodes, Top 10) go above those shown; the list keeps its
    // first row in place by default, which hid them. At the top, it stays at the top.
    val topRow = when { phone && shown != null -> "hero"; resumeHere.isNotEmpty() -> "resume"; top10.isNotEmpty() -> "top10"; else -> null }
    val lastTopRow = remember { arrayOfNulls<String>(1) }
    SideEffect {
        if (topRow != lastTopRow[0] && listState.firstVisibleItemIndex == 0) listState.requestScrollToItem(0)
        lastTopRow[0] = topRow
    }
    // The card taken off Continue watching had the focus: once it has gone, back into the rows (not lost with it).
    LaunchedEffect(removing, resumeHere) {
        if (removing != null && resumeHere.none { it.progress.itemKey == removing }) { onRemoved(); focusSoon(rowsFocus) }
    }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val upRetry = remember { booleanArrayOf(false) }
    var focusedRow by remember { mutableStateOf<Any?>(null) }
    // No focusRestorer per row: it refused focus to a row that never had it, so Up could not enter the row above.
    fun Modifier.homeRow(key: Any) = onFocusChanged { if (it.hasFocus) focusedRow = key }
        .focusGroup()

    BoxWithConstraints(modifier) {
        // Rows stay one poster row high at least; the hero takes what is left (and drops its description first).
        val card: Dp = if (phone) 104.dp else if (maxHeight < 380.dp) 84.dp else 100.dp
        // A row: its name, the poster and its title, plus the focused poster's growth and ring. With less, the list
        // scrolled a little to fit the focused poster and cut the row's name under the hero (GitHub #49).
        val rowHeight = card * 1.5f + 88.dp
        val heroHeight = if (phone) 0.dp else (maxHeight - rowHeight - 12.dp).coerceIn(0.dp, 300.dp)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!phone && shown != null && heroHeight >= 110.dp) Hero(pid, shown, filmDetails, Modifier.heightIn(max = heroHeight), full = heroHeight >= 190.dp)
            // Two focus groups: this outer one handles leaving the rows (its exit rules would be replaced by the
            // focusRestorer's if both sat on the list); the list inside remembers the poster for coming back.
            val leftOpens = onLeft != null && categories?.isNotEmpty() == true
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    // Left with nothing further left: no focus change happens at all, so onExit below never hears of it.
                    .onPreviewKeyEvent { e ->
                        if (!leftOpens || e.type != KeyEventType.KeyDown || e.key != Key.DirectionLeft) return@onPreviewKeyEvent false
                        if (!focusManager.moveFocus(FocusDirection.Left)) onLeft?.invoke()
                        true
                    }
                    .focusProperties {
                        onExit = {
                            if (requestedFocusDirection == FocusDirection.Left && leftOpens) { cancelFocusChange(); onLeft?.invoke() }
                            val at = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == focusedRow }?.index
                            if (requestedFocusDirection == FocusDirection.Up && at != null && at > 0) {
                                cancelFocusChange()
                                // Bring the row above into view, then move Up again: it is now the nearest thing above.
                                // (A row group that never had the focus refuses requestFocus.) If the row above has
                                // nothing to focus yet (still loading), the focus stays where it is.
                                if (!upRetry[0]) scope.launch {
                                    listState.scrollToItem(at - 1)
                                    // A row coming into view needs a frame or two before it has a size (its titles load).
                                    kotlinx.coroutines.withTimeoutOrNull(1_000) {
                                        while ((listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at - 1 }?.size ?: 0) <= 0) withFrameNanos { }
                                    }
                                    upRetry[0] = true
                                    focusManager.moveFocus(FocusDirection.Up)
                                    upRetry[0] = false
                                }
                            }
                        }
                    }
                    .focusGroup(),
            ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("library_rows")
                    .focusRequester(rowsFocus)
                    .focusRestorer()
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(if (phone) 16.dp else 10.dp), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                if (phone && shown != null) item(key = "hero") { Hero(pid, shown, filmDetails, Modifier.fillMaxWidth(), full = true, page = pool.indexOf(shown), pages = pool.size) }
                if (resumeHere.isNotEmpty()) item(key = "resume") { Box(Modifier.homeRow("resume")) { ResumeRow(pid, resumeHere, if (phone) 200.dp else card * 3.4f, newEpisodes, onResumeHold) } }
                if (top10.isNotEmpty()) item(key = "top10") { Box(Modifier.homeRow("top10")) { TitleRow(pid, t("Top 10 today"), "top10", top10, card, newEpisodes, highlight, ranked = true, showAll = null) } }
                because?.let { (name, titles) ->
                    item(key = "because") { Box(Modifier.homeRow("because")) { TitleRow(pid, tf("Because you watched %s", name), "because", titles, card, newEpisodes, highlight, showAll = null) } }
                }
                watchlists.forEach { (tracker, titles) ->
                    val key = "watchlist_" + tracker.name.lowercase()
                    val name = if (tracker == app.tiviate.data.Tracker.TRAKT) t("Trakt watchlist") else t("Simkl watchlist")
                    item(key = key) { Box(Modifier.homeRow(key)) { TitleRow(pid, name, key, titles, card, newEpisodes, highlight, showAll = null) } }
                }
                if (recent.isNotEmpty()) item(key = "recent") {
                    Box(Modifier.homeRow("recent")) {
                        TitleRow(pid, t("Recently added"), "recent", recent, card, newEpisodes, highlight) { nav.push(Screen.LibraryAll(series = false, category = null, all = true, newest = true)) }
                    }
                }
                if (saved) {
                    if (savedMovies.isNotEmpty()) item(key = "mylist_movies") { Box(Modifier.homeRow("mylist_movies")) { TitleRow(pid, t("Movies"), "mylist_movies", savedMovies, card, newEpisodes, highlight, showAll = null) } }
                    if (savedSeries.isNotEmpty()) item(key = "mylist_series") { Box(Modifier.homeRow("mylist_series")) { TitleRow(pid, t("Series"), "mylist_series", savedSeries, card, newEpisodes, highlight, showAll = null) } }
                    return@LazyColumn
                }
                if (myList.isNotEmpty()) item(key = "mylist") { Box(Modifier.homeRow("mylist")) { TitleRow(pid, t("My list"), "mylist", myList, card, newEpisodes, highlight, showAll = null) } }
                if (favorites.isNotEmpty()) item(key = "favorites") { Box(Modifier.homeRow("favorites")) { TitleRow(pid, t("Favorites"), "favorites", favorites, card, newEpisodes, highlight, showAll = null) } }
                if (categories?.isEmpty() == true) item(key = "empty") { EmptyLibrary(pid, series) }
                items(categories.orEmpty(), key = { "c:" + it.name }) { c ->
                    // Each group's row asks for its own first posters only when it comes into view.
                    val titles by remember(pid, series, c.name) { if (series) vod.seriesIn(pid, c.name, 20) else vod.moviesIn(pid, c.name, 20) }
                        .collectAsStateWithLifecycle(null)
                    Box(Modifier.homeRow("c:" + c.name)) {
                        when {
                            titles == null -> Box(Modifier.fillMaxWidth().height(card * 1.5f + 100.dp)) // loading: the row's room
                            titles!!.isNotEmpty() -> TitleRow(pid, c.name ?: t("Other"), c.name ?: "other", titles!!, card, newEpisodes, highlight) {
                                nav.push(Screen.LibraryAll(series = series, category = c.name, all = false))
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

/** A tab with nothing in it: says so, why when the provider's list failed to load, and offers to load it again. */
@Composable
private fun EmptyLibrary(pid: Long, series: Boolean) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    // Titles there, but every group of the tab hidden.
    val groups by remember(pid, series) { graph.library.groups(pid, series) }.collectAsStateWithLifecycle(null)
    if (groups == null) return
    if (groups?.isNotEmpty() == true) {
        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("library_groups_hidden"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(t("Every group is hidden."), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
            ActionButton(t("Manage groups"), { nav.push(Screen.ManageLibraryGroups(pid, series)) }, tag = "library_groups_hidden_manage")
        }
        return
    }
    val problems by graph.playlists.libraryProblems.collectAsStateWithLifecycle()
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(loading) { if (loading) { delay(8_000); loading = false } }
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("library_empty"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            if (series) t("This playlist has no series yet.") else t("This playlist has no films yet."),
            style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold),
        )
        problems[pid]?.let {
            Text(tf("The provider's list could not be loaded: %s", it), modifier = Modifier.testTag("library_problem"), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        }
        app.tiviate.ui.components.ActionButton(
            if (loading) t("Loading…") else t("Try again"),
            { if (!loading) { loading = true; graph.playlists.reloadLibrary(pid) } },
            tag = "library_retry",
        )
    }
}

/** One title large: its name, facts, rating, description (when there is room) and Watch now / More info. */
@Composable
private fun Hero(pid: Long, shown: Any, filmDetails: Map<Long, XtreamDetails>, modifier: Modifier, full: Boolean, page: Int = 0, pages: Int = 0) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val phone = LocalFormFactor.current == FormFactor.PHONE
    fun details() = when (shown) {
        is MovieEntity -> nav.push(Screen.MovieDetails(pid, shown.streamId))
        is SeriesEntity -> nav.push(Screen.SeriesDetails(pid, shown.seriesId))
        else -> Unit
    }
    fun watch() {
        if (shown is SeriesEntity) {
            scope.launch {
                val playlist = graph.playlists.get(pid) ?: return@launch
                val play = runCatching { graph.library.seriesPlay(playlist, shown) }.getOrNull()
                if (play != null) nav.push(Screen.VodPlayer(play)) else details()
            }
            return
        }
        val film = shown as? MovieEntity ?: return
        scope.launch {
            val playlist = graph.playlists.get(pid) ?: return@launch
            val at = graph.db.vod().progress(pid, LibraryRepository.movieKey(film.streamId))?.takeIf { !it.finished }?.positionMs ?: 0
            nav.push(Screen.VodPlayer(graph.library.moviePlay(playlist, film, at)))
        }
    }
    if (phone) {
        // Owner, 15 Dec ("when the carousel changes the whole screen shakes"; "the poster is cut"): a card of a fixed height,
        // titles fading into each other inside it so the rows below never move; the poster whole on the left (filling the
        // card cut posters off), the same picture darkened behind for atmosphere.
        Box(modifier.fillMaxWidth().height(312.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).background(Tokens.Surface).border(1.dp, Tokens.TileEdge, androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).testTag("library_hero")) {
            Crossfade(shown, animationSpec = if (ThemeState.animations) tween(500) else snap(), label = "hero card") { item ->
                val (name, parts, rating) = when (item) {
                    is MovieEntity -> Triple(item.name, filmParts(filmDetails[item.streamId] ?: XtreamDetails()), filmDetails[item.streamId]?.rating ?: item.rating)
                    is SeriesEntity -> Triple(item.name, seriesParts(item), item.rating)
                    else -> Triple("", emptyList(), null)
                }
                val poster = when (item) { is MovieEntity -> item.poster; is SeriesEntity -> item.cover; else -> null }
                val wide = when (item) { is MovieEntity -> filmDetails[item.streamId]?.backdrop; is SeriesEntity -> item.backdrop; else -> null }
                val plot = when (item) { is MovieEntity -> filmDetails[item.streamId]?.plot; is SeriesEntity -> item.plot; else -> null }
                Box(Modifier.fillMaxSize()) {
                    RemoteImage(wide ?: poster, Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Tokens.Background.copy(alpha = 0.72f)))
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Tokens.Background.copy(alpha = 0.9f))))
                    Column(Modifier.fillMaxSize().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 26.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Box(
                                Modifier.fillMaxHeight().aspectRatio(2f / 3f).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(Tokens.Raised)
                                    .border(1.dp, Tokens.Outline, androidx.compose.foundation.shape.RoundedCornerShape(16.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(name.take(1), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 40.sp, fontWeight = FontWeight.Bold))
                                RemoteImage(poster ?: wide, Modifier.fillMaxSize())
                            }
                            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)) {
                                Text(name, maxLines = 3, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.2).sp))
                                MetaLine(parts.take(2), rating)
                                plot?.takeIf { it.isNotBlank() }?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp)) }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ActionButton(t("Watch now"), ::watch, Modifier.weight(1f), primary = true, tag = "hero_play", icon = Icons.Rounded.PlayArrow)
                            ActionButton(t("More info"), ::details, Modifier.weight(1f), tag = "hero_info", icon = Icons.Rounded.Info)
                        }
                    }
                }
            }
            // Which of the titles in turn this is; outside the crossfade, so the dots don't fade with the card.
            if (pages > 1 && page >= 0) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(pages) { i -> Box(Modifier.height(6.dp).width(if (i == page) 18.dp else 6.dp).background(if (i == page) Tokens.Cyan else Tokens.TextSecondary.copy(alpha = 0.4f), androidx.compose.foundation.shape.CircleShape)) }
            }
        }
        return
    }
    Column(modifier.fillMaxWidth(0.58f).padding(top = 8.dp).testTag("library_hero"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (shown) {
            is MovieEntity -> {
                val d = filmDetails[shown.streamId] ?: XtreamDetails()
                TitleInfo(shown.name, filmParts(d), d.rating ?: shown.rating, if (full) d.plot else null, 2, big = true)
            }
            is SeriesEntity -> TitleInfo(shown.name, seriesParts(shown), shown.rating, if (full) shown.plot else null, 2, big = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton(t("Watch now"), ::watch, primary = true, tag = "hero_play", icon = Icons.Rounded.PlayArrow)
            ActionButton(t("More info"), ::details, tag = "hero_info", icon = Icons.Rounded.Info)
        }
    }
}

/** A row of posters with its name; the last card opens all of them ([showAll], when there are more). */
@Composable
private fun TitleRow(
    pid: Long, name: String, key: String, titles: List<Any>, card: Dp, newEpisodes: List<Long>, onHighlight: (Any) -> Unit, ranked: Boolean = false,
    showAll: (() -> Unit)?,
) {
    val nav = LocalNavigator.current
    // Phones: "Show all ›" at the end of the row's name, as phone apps have it; a pill under every short row left the page
    // full of gaps and repeated buttons (TV keeps the pill: Up and Down go through it).
    val phone = LocalFormFactor.current == FormFactor.PHONE
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold))
            if (phone && showAll != null) FocusSurface(onClick = showAll, modifier = Modifier.testTag("library_all_$key"), container = Color.Transparent, shape = Tokens.PillShape, scale = 1f) {
                Text(t("Show all") + "  ›", Modifier.padding(horizontal = 10.dp, vertical = 8.dp), style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
            }
        }
        LazyRow(Modifier.roomForFocus().testTag("library_row_$key"), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(titles, key = { _, it -> if (it is MovieEntity) "m${it.streamId}" else "s${(it as SeriesEntity).seriesId}" }) { i, item ->
                val tag = "library_row_${key}_item_$i"
                when (item) {
                    is MovieEntity -> PosterCard(item.name, item.poster, tag, { if (it) onHighlight(item) }, width = card, rank = if (ranked) i + 1 else null) {
                        nav.push(Screen.MovieDetails(pid, item.streamId))
                    }
                    is SeriesEntity -> PosterCard(
                        item.name, item.cover, tag, { if (it) onHighlight(item) },
                        newTag = item.seriesId.takeIf { it in newEpisodes }?.let { "library_new_$it" }, width = card, rank = if (ranked) i + 1 else null,
                    ) { nav.push(Screen.SeriesDetails(pid, item.seriesId)) }
                }
            }
            if (!phone && showAll != null && titles.size >= 20) item(key = "all") {
                FocusSurface(onClick = showAll, modifier = Modifier.width(card).aspectRatio(2f / 3f).testTag("library_all_$key"), shape = Tokens.SmallShape, scale = 1.05f) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(t("Show all"), style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                    }
                }
            }
        }
        if (!phone && showAll != null && titles.size < 20) {
            // Few titles: the row shows them all, so "Show all" is only the group's grid (with its chips).
            FocusSurface(onClick = showAll, modifier = Modifier.testTag("library_all_$key"), shape = Tokens.PillShape, scale = 1.04f) {
                Text(t("Show all"), Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
        }
    }
}

/** Continue watching: wide cards with the picture, the title and how much is left, or a series' next episode. Hold OK: [onHold]. */
@Composable
private fun ResumeRow(pid: Long, resume: List<Resume>, cardWidth: Dp, newEpisodes: List<Long>, onHold: (Resume) -> Unit) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val phone = LocalFormFactor.current == FormFactor.PHONE
    fun open(p: WatchProgressEntity) {
        if (p.seriesId != null) { nav.push(Screen.SeriesDetails(pid, p.seriesId)); return }
        val streamId = p.itemKey.removePrefix("movie:").toLongOrNull() ?: return
        scope.launch {
            val playlist = graph.playlists.get(pid) ?: return@launch
            val movie = graph.db.vod().movie(pid, streamId) ?: return@launch
            // A locked group's film goes by its details, which ask for the PIN.
            if (!graph.player.unlocked.value && app.tiviate.data.Parental.libraryLocked(graph.settings.latest, pid, false, movie.category)) { nav.push(Screen.MovieDetails(pid, streamId)); return@launch }
            nav.push(Screen.VodPlayer(graph.library.moviePlay(playlist, movie, p.positionMs)))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(t("Continue watching"), style = AppTextStyle(color = Tokens.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold))
        LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(resume, key = { _, r -> r.progress.itemKey }) { i, r ->
                val p = r.progress
                val next = r.next
                FocusSurface(
                    onClick = { if (next != null) nav.push(Screen.VodPlayer(next)) else open(p) },
                    modifier = Modifier.width(cardWidth).testTag(if (next != null) "library_next_$i" else "library_resume_$i"),
                    onLongClick = { onHold(r) },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    edge = Tokens.TileEdge,
                ) {
                    val label = next?.title ?: if (p.finished) p.title.substringBefore(" · ") else p.title
                    val left = if (next != null || p.finished) t("Next episode") else tf("%s left", clock(p.durationMs - p.positionMs))
                    if (!phone) Row(Modifier.fillMaxWidth().height(84.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.fillMaxHeight().aspectRatio(16f / 9f).background(Tokens.Raised), contentAlignment = Alignment.Center) {
                            RemoteImage(next?.poster ?: p.poster, Modifier.fillMaxSize())
                            androidx.tv.material3.Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(34.dp).background(Tokens.Scrim, androidx.compose.foundation.shape.CircleShape).padding(6.dp))
                            if (p.seriesId != null && p.seriesId in newEpisodes) NewEpisodesTag("library_resume_new_${p.seriesId}", Modifier.align(Alignment.TopStart))
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                            Text(left, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                            if (next == null && !p.finished) ProgressLine((p.positionMs.toFloat() / p.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f))
                        }
                    } else Column {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Tokens.Raised), contentAlignment = Alignment.Center) {
                            RemoteImage(next?.poster ?: p.poster, Modifier.fillMaxSize())
                            androidx.tv.material3.Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(40.dp).background(Tokens.Scrim, androidx.compose.foundation.shape.CircleShape).padding(7.dp))
                            if (p.seriesId != null && p.seriesId in newEpisodes) NewEpisodesTag("library_resume_new_${p.seriesId}", Modifier.align(Alignment.TopStart))
                        }
                        // Finished, next episode not known (provider didn't answer): the card opens the series.
                        if (next == null && !p.finished) ProgressLine((p.positionMs.toFloat() / p.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f))
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            // Next episode not known: the series' name (the card opens it), not the episode already watched.
                            app.tiviate.ui.components.ScrollText(next?.title ?: if (p.finished) p.title.substringBefore(" · ") else p.title, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
                            Text(
                                if (next != null || p.finished) t("Next episode") else tf("%s left", clock(p.durationMs - p.positionMs)),
                                style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                            )
                        }
                    }
                }
            }
        }
    }
}

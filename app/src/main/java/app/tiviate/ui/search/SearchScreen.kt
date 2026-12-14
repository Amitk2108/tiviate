package app.tiviate.ui.search

import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.components.FocusRoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tiviate.ui.player.VideoSlot
import app.tiviate.ui.player.backgroundWithHole
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.tv.material3.Text
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import app.tiviate.core.sports.GameState
import app.tiviate.data.BoardGame
import app.tiviate.data.ProgrammeHit
import app.tiviate.data.SearchResult
import app.tiviate.data.SportsBoard
import app.tiviate.data.SportsDay
import app.tiviate.data.SportsGame
import app.tiviate.data.SportsNow
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.player.Choice
import app.tiviate.ui.player.ChoiceDialog
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.Screen
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import app.tiviate.ui.t
import app.tiviate.ui.tf

/** The last search, kept while the app runs: Back from a result returns to it. */
private var lastSearch = ""

/**
 * Channels by name and what's on now/next by title. Results update as the viewer types. With nothing typed, and on
 * the Sports screen ([sports]), the sport in the viewer's own guide: OK plays a game on now, or reminds of a later one.
 * With scores on (Settings → Sports), the Sports screen and a phone's empty Search show the scores board above it.
 */
@Composable
fun SearchScreen(sports: Boolean = false, radar: Boolean = false) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    // Reddit (n8th8n): Back from a film or series opened from the results came to an empty search.
    var text by remember { mutableStateOf(if (sports || radar) "" else lastSearch) }
    LaunchedEffect(text) { if (!sports && !radar) lastSearch = text }
    var result by remember { mutableStateOf(SearchResult(emptyList(), emptyList())) }
    var searching by remember { mutableStateOf(false) }
    var userAgent by remember { mutableStateOf<String?>(null) }
    // Every enabled playlist is searched, the one in use first (Reddit, n8th8n): what others' results need to show and play.
    var activePid by remember { mutableStateOf<Long?>(null) }
    var playlistsById by remember { mutableStateOf<Map<Long, app.tiviate.data.db.PlaylistEntity>>(emptyMap()) }
    val field = remember { FocusRequester() }
    val context = androidx.compose.ui.platform.LocalContext.current
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { delay(2_500); toast = null } }
    var games by remember { mutableStateOf<SportsNow?>(null) }
    // Radar (GitHub #77): what just started and what starts soon, of one kind (null: all).
    var radarKind by remember { mutableStateOf<app.tiviate.core.match.ProgrammeKind?>(null) }
    var radarNow by remember { mutableStateOf<app.tiviate.data.RadarNow?>(null) }
    val radarFirst = remember { FocusRequester() }
    val liveOnlyChip = remember { FocusRequester() }
    // "Choose a channel": each row's label and channel, for a game in the guide or on the board alike.
    var choosing by remember { mutableStateOf<List<Pair<String, ChannelEntity>>?>(null) }
    var menu by remember { mutableStateOf<BoardGame?>(null) }
    // Spoiler-free: the games whose score the viewer asked to see (this visit only).
    var revealed by remember { mutableStateOf(emptySet<String>()) }
    // A game's page (hold OK → Game details).
    var detailsFor by remember { mutableStateOf<BoardGame?>(null) }
    // Preview on focus (Settings → Sports, an imd-tv idea): resting on a live game plays its channel beside the board.
    var focusedGame by remember { mutableStateOf<BoardGame?>(null) }
    var focusedHit by remember { mutableStateOf<app.tiviate.data.ProgrammeHit?>(null) }
    val firstGame = remember { FocusRequester() }
    val firstCard = remember { FocusRequester() }
    val todayTab = remember { FocusRequester() }
    val body = remember { FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val phone = app.tiviate.ui.components.usesBottomSheets()
    val scoresOn by remember { graph.settings.screenSettings.map<app.tiviate.data.AppSettings, Boolean?> { it.sportsScores } }.collectAsStateWithLifecycle(null)
    // Settings → Sports → Show Sports off: the empty Search leaves the games out too.
    val sportsShown by remember { graph.settings.screenSettings.map { it.showSports } }.collectAsStateWithLifecycle(graph.settings.latest.showSports)
    // A TV's Search never shows (or asks for) scores.
    val showBoard = !radar && (sports || (phone && text.isBlank() && sportsShown))
    var day by remember { mutableStateOf(SportsDay.TODAY) }
    var board by remember { mutableStateOf<SportsBoard?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    // Where the focus starts is decided once: a refresh never takes it back, nor does a board that arrives after a key press.
    var placed by remember { mutableStateOf(false) }
    val focusedCard = remember { arrayOfNulls<FocusRequester>(1) } // the board card with the focus
    val opener = remember { arrayOfNulls<FocusRequester>(1) } // the board card whose dialog is open
    var moved by remember { mutableStateOf(false) }

    val speech = remember {
        android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    }
    val canSpeak = remember { context.packageManager.resolveActivity(speech, 0) != null }
    val listen = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { text = it }
    }
    LaunchedEffect(Unit) { if (radar) focusSoon(radarFirst) else if (!sports) focusSoon(field) }
    LaunchedEffect(Unit) {
        val pid = graph.settings.settings.first().activePlaylistId
        userAgent = pid?.let { graph.playlists.get(it)?.userAgent }
    }
    // While on screen (not behind the TV's home screen): the guide's games and the board, again every 30 seconds.
    LifecycleStartEffect(day, showBoard, reload, sportsShown, radarKind) {
        val job = scope.launch {
            while (true) {
                val pid = graph.settings.settings.first().activePlaylistId
                if (radar) radarNow = pid?.let { graph.channels.radar(it, radarKind) } ?: app.tiviate.data.RadarNow(emptyList(), emptyList())
                else if (sports || sportsShown) games = pid?.let { graph.channels.sports(it) } ?: SportsNow(emptyList(), emptyList())
                if (showBoard) board = graph.scores.board(pid, day)
                delay(30_000)
            }
        }
        onStopOrDispose { job.cancel() }
    }
    // Scores off: the first game in the guide. On: the Today tab at once, then the first card if the viewer is still there.
    LaunchedEffect(scoresOn) { if (sports && scoresOn == true && !placed) focusSoon(todayTab) }
    // Keyed on the games and the board so it runs once their cards are laid out (a request before that is ignored).
    LaunchedEffect(games, scoresOn) {
        val found = games ?: return@LaunchedEffect
        if (!sports || scoresOn != false || placed) return@LaunchedEffect
        placed = true
        val liveOnly = graph.settings.latest.sportsLiveOnly
        if (found.onNow.isNotEmpty() || found.events.isNotEmpty() || (!liveOnly && found.later.isNotEmpty())) focusSoon(firstGame) else focusSoon(liveOnlyChip)
    }
    LaunchedEffect(board) {
        val b = board ?: return@LaunchedEffect
        if (!sports || placed) return@LaunchedEffect
        placed = true
        if (!moved) focusSoon(if (b.mine.isNotEmpty() || b.leagues.isNotEmpty()) firstCard else todayTab)
    }
    // Watching while searching (GitHub issue #5): the playing channel stays in view, above (phones) or beside the title.
    val current by graph.player.current.collectAsStateWithLifecycle()
    var videoRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val searchSettings by graph.settings.screenSettings.collectAsStateWithLifecycle(app.tiviate.data.AppSettings())
    // Films and series whose name matches (Settings can leave them out): label, kind, where OK goes.
    var titles by remember { mutableStateOf<List<Triple<String, String, Screen>>>(emptyList()) }
    // A kids profile (Settings → Profiles): channels of its groups only, no films or series.
    val kids by graph.profiles.kidsOn.collectAsStateWithLifecycle(false)
    LaunchedEffect(text, searchSettings.searchFavoritesFirst, searchSettings.searchLibrary, kids) {
        searching = text.isNotBlank()
        delay(300) // debounce typing
        val pid = graph.settings.settings.first().activePlaylistId ?: run { searching = false; return@LaunchedEffect }
        userAgent = graph.playlists.get(pid)?.userAgent
        val enabled = graph.playlists.playlists.first().filter { it.enabled }
        activePid = pid
        playlistsById = enabled.associateBy { it.id }
        val others = enabled.map { it.id }.filter { it != pid }
        // Channels at once, the guide's programmes after: on a TV with big guides those took 15 s, and the channels
        // waited with them under "Nothing found" (GitHub #52).
        result = if (text.isBlank()) SearchResult(emptyList(), emptyList()) else
            SearchResult((listOf(pid) + others).flatMap { graph.channels.searchChannels(it, text, searchSettings.searchFavoritesFirst) }, emptyList())
        val q = text.trim()
        titles = if (q.length < 2 || !searchSettings.searchLibrary || kids) emptyList() else (listOf(pid) + others).flatMap { id ->
            // Another playlist's titles say whose they are.
            val from = playlistsById[id]?.name?.takeIf { id != pid }?.let { "  ·  $it" }.orEmpty()
            graph.db.vod().findMovies(id, q).map { Triple(it.name, t("Movies") + from, Screen.MovieDetails(id, it.streamId) as Screen) } +
                graph.db.vod().findSeries(id, q).map { Triple(it.name, t("Series") + from, Screen.SeriesDetails(id, it.seriesId)) }
        }
        if (text.isNotBlank()) result = graph.channels.search(pid, text, searchSettings.searchFavoritesFirst, result.channels, others)
        searching = false
    }

    // Fullscreen is the player at the root: Sports often sits over the guide, where Back led to the guide (owner, on his TV).
    fun fullscreen() = nav.replaceAll(app.tiviate.ui.Screen.Player)

    // A result plays in view and the search stays; the channel already playing goes fullscreen.
    fun play(channel: ChannelEntity) {
        // The search led somewhere: it goes into the recent searches (Settings can turn them off).
        if (searchSettings.searchHistoryOn && text.isNotBlank()) {
            val q = text
            graph.appScope.launch { graph.settings.update { it.copy(recentSearches = app.tiviate.data.rememberSearch(it.recentSearches, q)) } }
        }
        if (channel.stableKey == current?.stableKey && channel.playlistId == current?.playlistId) fullscreen()
        else graph.player.tune(channel, if (channel.playlistId == activePid) userAgent else playlistsById[channel.playlistId]?.userAgent)
    }

    // Preview on focus: after a moment on a live game's card, its best channel plays beside the board.
    LaunchedEffect(focusedGame?.game?.id, searchSettings.sportsPreview) {
        val g = focusedGame ?: return@LaunchedEffect
        if (!searchSettings.sportsPreview || g.game.state != GameState.LIVE) return@LaunchedEffect
        kotlinx.coroutines.delay(1_500)
        val best = g.channels.firstOrNull()?.channel ?: return@LaunchedEffect
        if (best.stableKey != current?.stableKey || best.playlistId != current?.playlistId) graph.player.tune(best, userAgent)
    }

    // A game on several channels asks which one first.
    fun choose(rows: List<Pair<String, ChannelEntity>>) {
        if (rows.size > 1) choosing = rows else play(rows.first().second)
    }

    fun watch(game: SportsGame) { opener[0] = null; choose(game.channels.map { it.name to it }) }

    // The dialog's rows had the focus: it goes back to the card that opened it (a board card by its own requester:
    // the body's focusRestorer lost cards inside the board's rows and fell back to the day tabs).
    fun closeChoice() {
        choosing = null
        val card = opener[0]
        scope.launch { focusSoon(card ?: body) }
    }

    fun closeMenu() {
        menu = null
        val card = opener[0]
        scope.launch { focusSoon(card ?: body) }
    }

    // Later programmes and games: a press sets (or cancels) a reminder instead of switching now.
    fun remindOf(channel: ChannelEntity, title: String, startMs: Long) {
        graph.appScope.launch {
            val set = app.tiviate.data.Reminders.toggle(context, graph.settings, channel, title, startMs)
            toast = if (set) tf("Reminder set for %s", app.tiviate.ui.guide.dayLabel(startMs, System.currentTimeMillis()) + " " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(startMs))) else t("Reminder cancelled")
        }
    }

    fun remind(hit: ProgrammeHit) = remindOf(hit.channel, hit.programme.title, hit.programme.startMs)

    fun hidden(g: BoardGame) = scoreHidden(g, searchSettings.sportsHideScores, revealed)

    // OK on a card: a game on now (or starting within 10 minutes) plays, a later one gets a reminder, a finished one
    // shows its hidden score (spoiler-free), else nothing.
    fun openGame(g: BoardGame) {
        opener[0] = focusedCard[0]
        val game = g.game
        if (game.state == GameState.POST) {
            if (hidden(g)) revealed = revealed + game.id
            return
        }
        val best = g.channels.firstOrNull()
        when {
            best == null -> toast = t("None of your channels lists this game yet")
            // A tournament's start is only a date: no reminder at midnight in New York, its channels play.
            game.state == GameState.LIVE || game.allDay || game.startMs - System.currentTimeMillis() <= 10 * 60_000L ->
                choose(g.channels.map { channelLabel(it) to it.channel })
            else -> remindOf(best.channel, gameName(g), game.startMs)
        }
    }

    // Hold OK: show a hidden score, the game's page, follow or unfollow its teams (races, tournaments and fight cards have none).
    fun holdGame(g: BoardGame) {
        opener[0] = focusedCard[0]
        menu = g
    }

    fun hits(list: List<SportsGame>) = list.map { ProgrammeHit(it.programme, it.channels.first()) }

    fun playArchive(hit: app.tiviate.data.ProgrammeHit) {
        val p = hit.programme
        graph.appScope.launch {
            val playlist = graph.playlists.get(hit.channel.playlistId)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (graph.player.playCatchup(hit.channel, playlist, p.title, p.startMs, p.stopMs)) nav.back() else play(hit.channel)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().backgroundWithHole(Tokens.Background, { videoRect.takeIf { current != null } }).imePadding().testTag(if (sports) "sports_screen" else if (radar) "radar_screen" else "search_screen")
            .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) moved = true; false }
            // While a dialog is open, the cards behind it can't take the focus.
            .focusProperties { onEnter = { if (choosing != null || menu != null) cancelFocusChange() } }.focusGroup(),
    ) {
    if (phone && current != null) {
        VideoSlot(app.tiviate.data.DisplayMode.FIT, 100, Modifier.fillMaxWidth().heightIn(max = 280.dp).aspectRatio(16f / 9f).testTag("search_video"), onBounds = { videoRect = it })
    }
    // The title and the field stay put while the results scroll beneath them: after a search scrolled
    // down, typing again needed scrolling all the way back up to reach the field.
    Column(Modifier.fillMaxWidth().padding(Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (sports) t("Sports") else if (radar) t("Radar") else t("Search"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
                // Reddit (flchamp89): the space beside the preview stayed empty; it shows the highlighted game.
                if ((sports || radar) && !phone) focusedHit?.let { hit ->
                    Column(Modifier.padding(end = 28.dp).testTag("sports_details"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(hit.channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                        Text(hit.programme.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
                        Text("${formatTime(hit.programme.startMs)} – ${formatTime(hit.programme.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                        hit.programme.description?.let { Text(it, maxLines = 4, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize)) }
                    }
                }
            }
            if (!phone && current != null) {
                // The preview names its channel, and OK on it goes fullscreen (owner: there was no way to make it bigger).
                var previewFocused by remember { mutableStateOf(false) }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FocusSurface(
                        onClick = ::fullscreen,
                        modifier = Modifier.width(320.dp).aspectRatio(16f / 9f).testTag("search_video_full").onFocusChanged { previewFocused = it.isFocused },
                        container = androidx.compose.ui.graphics.Color.Transparent, focusedContainer = androidx.compose.ui.graphics.Color.Transparent, scale = 1f,
                    ) {
                        VideoSlot(app.tiviate.data.DisplayMode.FIT, 100, Modifier.fillMaxSize().testTag("search_video"), onBounds = { videoRect = it })
                    }
                    Text(
                        current?.name.orEmpty() + if (previewFocused) " · " + t("Fullscreen") else "",
                        modifier = Modifier.width(320.dp).testTag("search_video_channel"), maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        style = TextStyle(color = if (previewFocused) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
        if (!sports && !radar) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvTextField(
                    t("Channel or programme"), text, { text = it }, Modifier.weight(1f).focusRequester(field),
                    tag = "search_field", hint = t("Type a name…"), keyboardType = KeyboardType.Text,
                    onSearch = { }, clearable = true,
                )
                // Voice search, where the device has a speech recognizer (many Fire TVs don't: the button stays away there).
                if (canSpeak) app.tiviate.ui.components.ActionButton(t("Voice search"), { runCatching { listen.launch(speech) } }, tag = "search_voice", icon = androidx.compose.material.icons.Icons.Rounded.Mic)
            }
        }
    }
    Column(
        // Room on top: the scrolling page cut off the top of a focused chip in its first row (Radar's kinds).
        Modifier.weight(1f).fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = Tokens.SafeMargin).padding(top = 6.dp, bottom = Tokens.SafeMargin)
            .focusRequester(body).focusRestorer().focusGroup(),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // Recent searches under the empty field: OK fills it in.
        // Phones reach Radar from here (a TV from its side menu).
        if (phone && !sports && !radar && text.isBlank()) {
            app.tiviate.ui.components.ActionButton(t("Radar: just started and starting soon"), { nav.push(Screen.Radar) }, tag = "search_radar", icon = androidx.compose.material.icons.Icons.Rounded.Radar)
        }
        if (radar) {
            val kinds = listOf(null to t("All")) + listOf(
                app.tiviate.core.match.ProgrammeKind.SPORTS to t("Sports"), app.tiviate.core.match.ProgrammeKind.MOVIES to t("Movies"),
                app.tiviate.core.match.ProgrammeKind.SERIES to t("Series"), app.tiviate.core.match.ProgrammeKind.NEWS to t("News"),
                app.tiviate.core.match.ProgrammeKind.KIDS to t("Kids"), app.tiviate.core.match.ProgrammeKind.DOCUMENTARIES to t("Documentaries"),
            )
            androidx.compose.foundation.lazy.LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(kinds) { i, (kind, label) ->
                    app.tiviate.ui.library.Chip(label, kind == radarKind, "radar_kind_$i", if (i == 0) Modifier.focusRequester(radarFirst) else Modifier) {
                        if (kind != radarKind) { radarKind = kind; radarNow = null }
                    }
                }
            }
            val found = radarNow
            val secondary = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)
            when {
                found == null -> Text(t("Loading…"), style = secondary)
                found.started.isEmpty() && found.soon.isEmpty() ->
                    Text(t("Nothing in your TV guide starts around now. Radar lists what the guide shows starting in the last half hour and the next two hours."), modifier = Modifier.testTag("radar_empty"), style = secondary)
                else -> {
                    ProgrammeSection(t("Just started"), found.started, "radar_started", withDay = false, onFocus = { focusedHit = it }) { play(it.channel) }
                    ProgrammeSection(t("Starting soon"), found.soon, "radar_soon", withDay = false, dayAfterMidnight = true, onFocus = { focusedHit = it }) { hit ->
                        // Started since the list was made: it plays (a reminder now would go off at once).
                        if (hit.programme.startMs <= System.currentTimeMillis()) play(hit.channel) else remind(hit)
                    }
                }
            }
        }
        if (!sports && !radar && text.isBlank() && searchSettings.searchHistoryOn && searchSettings.recentSearches.isNotEmpty()) {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                searchSettings.recentSearches.forEachIndexed { i, q -> app.tiviate.ui.components.ActionButton(q, { text = q }, tag = "recent_search_$i") }
                app.tiviate.ui.components.ActionButton(t("Clear searches"), {
                    graph.appScope.launch { graph.settings.update { it.copy(recentSearches = emptyList()) } }
                }, tag = "recent_search_clear")
            }
        }
        // Programmes watched lately: OK replays one from catch-up when it is over and the channel has it, else plays the channel.
        val watched = if (!sports && !radar && text.isBlank() && searchSettings.programmeHistoryOn) searchSettings.programmeHistory.mapNotNull(app.tiviate.data.WatchedProgramme::decode).take(10) else emptyList()
        if (watched.isNotEmpty()) {
            Section(t("Programmes you watched")) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val nowMs = System.currentTimeMillis()
                    watched.forEachIndexed { i, w ->
                        app.tiviate.ui.components.ActionButton("${app.tiviate.ui.guide.dayLabel(w.startMs, nowMs)} ${formatTime(w.startMs)}  ·  ${w.channel}  ·  ${w.title}", {
                            graph.appScope.launch {
                                val channel = graph.channels.byKey(w.playlistId, w.key) ?: return@launch
                                val playlist = graph.playlists.get(w.playlistId)
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    if (w.stopMs < System.currentTimeMillis() && graph.player.playCatchup(channel, playlist, w.title, w.startMs, w.stopMs)) nav.back() else play(channel)
                                }
                            }
                        }, tag = "watched_programme_$i")
                    }
                }
            }
        }
        if (!radar && (sports || (text.isBlank() && sportsShown))) {
            val found = games
            val liveOnly = searchSettings.sportsLiveOnly
            // Reddit (flchamp89): "Live events only" leaves out what starts later; the choice is kept.
            if (sports) app.tiviate.ui.library.Chip(
                t("Live events only") + ": " + (if (liveOnly) t("On") else t("Off")), liveOnly, "sports_live_only", Modifier.focusRequester(liveOnlyChip),
            ) { graph.appScope.launch { graph.settings.update { it.copy(sportsLiveOnly = !it.sportsLiveOnly) } } }
            val secondary = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)
            val withBoard = showBoard && scoresOn == true
            if (withBoard) {
                SportsBoardRows(board, day, { if (it != day) { day = it; board = null } }, firstCard, todayTab, ::openGame, ::holdGame, { focusedCard[0] = it }, ::hidden) { focusedGame = it }
            }
            // The guide's own rows are today's; under the board they leave out what it shows as SHOWING IT.
            if (!withBoard || day == SportsDay.TODAY) {
                val seen = if (withBoard) board?.seenProgrammes.orEmpty() else emptySet()
                when {
                    found == null -> if (sports && !withBoard) Text(t("Loading…"), style = secondary)
                    sports && !withBoard && found.onNow.isEmpty() && found.events.isEmpty() && (found.later.isEmpty() || liveOnly) ->
                        Text(t("No sports in your TV guide right now. Games show here when the guide lists them."), style = secondary)
                    else -> {
                        val onNow = found.onNow.filter { it.programme.id !in seen }
                        val later = if (liveOnly) emptyList() else found.later.filter { it.programme.id !in seen }
                        ProgrammeSection(t("Sports on now"), hits(onNow), "sports_now", withDay = false, first = firstGame, onFocus = { focusedHit = it }) { hit ->
                            watch(onNow.first { it.programme.id == hit.programme.id })
                        }
                        // The provider's event channels: the game is in the channel's name, mostly without a guide.
                        if (found.events.isNotEmpty()) Section(t("Events")) {
                            androidx.compose.foundation.lazy.LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                itemsIndexed(found.events, key = { _, c -> c.id }) { i, c ->
                                    FocusSurface(
                                        onClick = { play(c) },
                                        modifier = (if (i == 0 && onNow.isEmpty()) Modifier.focusRequester(firstGame) else Modifier).width(300.dp).testTag("sports_event_$i"),
                                    ) {
                                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            ChannelLogo(c, 32.dp)
                                            Text(c.name, maxLines = 3, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                                        }
                                    }
                                }
                            }
                        }
                        ProgrammeSection(
                            t("Sports later today"), hits(later), "sports_later", withDay = false, dayAfterMidnight = true,
                            first = firstGame.takeIf { onNow.isEmpty() && found.events.isEmpty() }, onFocus = { focusedHit = it },
                        ) { hit ->
                            val game = later.first { it.programme.id == hit.programme.id }
                            // Started since the list was made: it plays (a reminder now would go off at once).
                            if (game.programme.startMs <= System.currentTimeMillis()) watch(game) else remind(hit)
                        }
                    }
                }
            }
            if (showBoard && scoresOn == false) {
                Text(t("For scores and every game of your leagues, turn on Settings → Sports."), modifier = Modifier.testTag("sports_scores_hint"), style = secondary)
            }
        }

        if (text.isNotBlank() && result.channels.isEmpty() && result.programmes.isEmpty() && result.later.isEmpty() && result.archive.isEmpty() && titles.isEmpty()) {
            Text(if (searching) t("Searching…") else tf("Nothing found for “%s”", text), modifier = Modifier.testTag("search_status"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
        }
        if (result.channels.isNotEmpty()) {
            Section(t("Channels")) {
                // Columns of three, not one long row (GitHub #46); at most 50 are found, so no lazy list is needed.
                Row(
                    Modifier.roomForFocus().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(FocusRoom),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // GitHub #52: Down from a column's last channel goes on to the next column's first, so Down reaches them all.
                    val stops = List(result.channels.size) { FocusRequester() }
                    result.channels.withIndex().chunked(3).forEach { column ->
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            column.forEach { (i, c) ->
                                val step = Modifier.focusRequester(stops[i]).focusProperties {
                                    if (i % 3 == 2 && i + 1 < stops.size) down = stops[i + 1]
                                    if (i % 3 == 0 && i > 0) up = stops[i - 1]
                                }
                                FocusSurface(onClick = { play(c) }, modifier = Modifier.width(220.dp).then(step).testTag("search_channel_$i")) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        ChannelLogo(c, 44.dp)
                                        Column {
                                            Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                                            // Another playlist's channel says whose it is.
                                            if (c.playlistId != activePid) playlistsById[c.playlistId]?.let {
                                                Text(it.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("search_channel_playlist"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // The channel query stops at 50 matches; say so instead of silently cutting the rest off.
        if (result.channels.size >= 50) Text(
            tf("Showing the first %d channel matches — type more of the name to narrow them", result.channels.size),
            style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
        )
        ProgrammeSection(t("On now & next"), result.programmes, "search_programme", withDay = false) { play(it.channel) }
        ProgrammeSection(t("Later this week"), result.later, "search_later", withDay = true, onClick = ::remind)
        ProgrammeSection(t("Catch-up"), result.archive, "search_archive", withDay = true, onClick = ::playArchive)
        if (titles.isNotEmpty()) {
            Section(t("Movies & Series")) {
                LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(titles, key = { i, _ -> i }) { i, (name, kind, screen) ->
                        FocusSurface(onClick = {
                            if (searchSettings.searchHistoryOn) { val q = text; graph.appScope.launch { graph.settings.update { it.copy(recentSearches = app.tiviate.data.rememberSearch(it.recentSearches, q)) } } }
                            nav.push(screen)
                        }, modifier = Modifier.width(220.dp).testTag("search_title_$i")) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                                Text(kind, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                            }
                        }
                    }
                }
            }
        }
    }
    }
    // Over the screen, so it shows however far down the rows go.
    toast?.let {
        Text(
            it, modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp).background(Tokens.Raised, Tokens.PillShape)
                .padding(horizontal = 20.dp, vertical = 10.dp).testTag("search_toast"),
            style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium),
        )
    }
    choosing?.let { rows ->
        ChoiceDialog(
            t("Choose a channel"), rows.map { (label, c) -> Choice(label, c.stableKey == current?.stableKey) { closeChoice(); play(c) } },
            tag = "sports_channels", onDismiss = ::closeChoice,
        )
        BackHandler { closeChoice() }
    }
    menu?.let { g ->
        ChoiceDialog(
            gameName(g),
            (if (hidden(g)) listOf(Choice(t("Show score"), false) { closeMenu(); revealed = revealed + g.game.id }) else emptyList()) +
            sides(g).filter { it.id != null }.map { side ->
                Choice(if (side.id in g.followed) tf("Unfollow %s", side.name) else tf("Follow %s", side.name), false) {
                    closeMenu()
                    graph.appScope.launch {
                        toast = if (graph.scores.toggleFollow(g.game, side)) tf("Following %s", side.name) else tf("No longer following %s", side.name)
                        reload++
                    }
                }
            } + Choice(t("Game details"), false) { menu = null; detailsFor = g } +
                // An imd-tv idea: the game beside what's playing, in multi-view.
                (g.channels.firstOrNull()?.takeIf { g.game.state != GameState.POST }?.let { best ->
                    listOf(Choice(t("Watch in multi-view"), false) { closeMenu(); graph.multiViewExtra.value = best.channel; nav.push(app.tiviate.ui.Screen.MultiView) })
                } ?: emptyList()),
            tag = "sports_game_menu", onDismiss = ::closeMenu,
        )
        BackHandler { closeMenu() }
    }
    detailsFor?.let { g ->
        GameDetailsDialog(g, hidden(g)) { detailsFor = null; closeMenu() }
        BackHandler { detailsFor = null; closeMenu() }
    }
    }
}

/**
 * A row of programme cards: channel, title and time (with the day for other days, or with [dayAfterMidnight] once
 * past midnight). [first] goes on the first card.
 */
@Composable
private fun ProgrammeSection(
    title: String, hits: List<app.tiviate.data.ProgrammeHit>, tag: String, withDay: Boolean, dayAfterMidnight: Boolean = false,
    first: FocusRequester? = null,
    /** The card the focus rests on (Sports shows its details beside the preview). */
    onFocus: (app.tiviate.data.ProgrammeHit) -> Unit = {},
    onClick: (app.tiviate.data.ProgrammeHit) -> Unit,
) {
    if (hits.isEmpty()) return
    val now = System.currentTimeMillis()
    Section(title) {
        LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(hits, key = { _, h -> h.programme.id }) { i, hit ->
                FocusSurface(onClick = { onClick(hit) }, modifier = (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).width(300.dp).testTag("${tag}_$i")
                    .onFocusChanged { if (it.isFocused) onFocus(hit) }) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ChannelLogo(hit.channel, 32.dp)
                            Text(hit.channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                        }
                        Text(hit.programme.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                        val time = "${formatTime(hit.programme.startMs)} – ${formatTime(hit.programme.stopMs)}"
                        Text(
                            if (withDay || (dayAfterMidnight && !android.text.format.DateUtils.isToday(hit.programme.startMs))) {
                                app.tiviate.ui.guide.dayLabel(hit.programme.startMs, now) + " · " + time
                            } else time,
                            style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
        content()
        androidx.compose.foundation.layout.Spacer(Modifier.height(4.dp))
    }
}

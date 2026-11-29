package app.tiviate.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tiviate.ui.player.VideoSlot
import app.tiviate.ui.player.backgroundWithHole
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import app.tiviate.data.ProgrammeHit
import app.tiviate.data.SearchResult
import app.tiviate.data.SportsGame
import app.tiviate.data.SportsNow
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.player.Choice
import app.tiviate.ui.player.ChoiceDialog
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import app.tiviate.ui.t
import app.tiviate.ui.tf

/**
 * Channels by name and what's on now/next by title. Results update as the viewer types. With nothing typed, and on
 * the Sports screen ([sports]), the sport in the viewer's own guide: OK plays a game on now, or reminds of a later one.
 */
@Composable
fun SearchScreen(sports: Boolean = false) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf(SearchResult(emptyList(), emptyList())) }
    var userAgent by remember { mutableStateOf<String?>(null) }
    val field = remember { FocusRequester() }
    val context = androidx.compose.ui.platform.LocalContext.current
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { delay(2_500); toast = null } }
    var games by remember { mutableStateOf<SportsNow?>(null) }
    var choosing by remember { mutableStateOf<SportsGame?>(null) }
    val firstGame = remember { FocusRequester() }
    val body = remember { FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    LaunchedEffect(Unit) { if (!sports) focusSoon(field) }
    LaunchedEffect(Unit) {
        val pid = graph.settings.settings.first().activePlaylistId
        userAgent = pid?.let { graph.playlists.get(it)?.userAgent }
        games = pid?.let { graph.channels.sports(it) } ?: SportsNow(emptyList(), emptyList())
    }
    // Keyed on the games so it runs once their cards are laid out (a request before that is ignored).
    LaunchedEffect(games) {
        val found = games ?: return@LaunchedEffect
        if (sports && (found.onNow.isNotEmpty() || found.later.isNotEmpty())) focusSoon(firstGame)
    }
    // Watching while searching (GitHub issue #5): the playing channel stays in view, above (phones) or beside the title.
    val current by graph.player.current.collectAsStateWithLifecycle()
    val phone = app.tiviate.ui.components.usesBottomSheets()
    var videoRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    LaunchedEffect(text) {
        delay(300) // debounce typing
        val pid = graph.settings.settings.first().activePlaylistId ?: return@LaunchedEffect
        userAgent = graph.playlists.get(pid)?.userAgent
        result = if (text.isBlank()) SearchResult(emptyList(), emptyList()) else graph.channels.search(pid, text)
    }

    // A result plays in view and the search stays; the channel already playing goes back to watching.
    fun play(channel: ChannelEntity) {
        if (channel.stableKey == current?.stableKey && channel.playlistId == current?.playlistId) nav.back() else graph.player.tune(channel, userAgent)
    }

    // A game on several guide channels asks which one first.
    fun watch(game: SportsGame) {
        if (game.channels.size > 1) choosing = game else play(game.channels.first())
    }

    // The dialog's rows had the focus: it goes back to the card that opened it.
    fun closeChoice() {
        choosing = null
        scope.launch { focusSoon(body) }
    }

    // Later programmes: a press sets (or cancels) a reminder instead of switching now.
    fun remind(hit: ProgrammeHit) {
        graph.appScope.launch {
            val set = app.tiviate.data.Reminders.toggle(context, graph.settings, hit.channel, hit.programme.title, hit.programme.startMs)
            toast = if (set) tf("Reminder set for %s", app.tiviate.ui.guide.dayLabel(hit.programme.startMs, System.currentTimeMillis()) + " " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(hit.programme.startMs))) else t("Reminder cancelled")
        }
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
        Modifier.fillMaxSize().backgroundWithHole(Tokens.Background, { videoRect.takeIf { current != null } }).testTag(if (sports) "sports_screen" else "search_screen")
            // While "Choose a channel" is open, the cards behind it can't take the focus.
            .focusProperties { onEnter = { if (choosing != null) cancelFocusChange() } }.focusGroup(),
    ) {
    if (phone && current != null) {
        VideoSlot(app.tiviate.data.DisplayMode.FIT, 100, Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("search_video"), onBounds = { videoRect = it })
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(Tokens.SafeMargin)
            .focusRequester(body).focusRestorer().focusGroup(),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Text(if (sports) t("Sports") else t("Search"), modifier = Modifier.weight(1f), style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
            if (!phone && current != null) {
                VideoSlot(app.tiviate.data.DisplayMode.FIT, 100, Modifier.width(320.dp).aspectRatio(16f / 9f).testTag("search_video"), onBounds = { videoRect = it })
            }
        }
        if (!sports) TvTextField(t("Channel or programme"), text, { text = it }, Modifier.focusRequester(field), tag = "search_field", hint = t("Type a name…"), keyboardType = KeyboardType.Text)
        if (sports || text.isBlank()) {
            val found = games
            val secondary = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)
            when {
                found == null -> if (sports) Text(t("Loading…"), style = secondary)
                sports && found.onNow.isEmpty() && found.later.isEmpty() ->
                    Text(t("No sports in your TV guide right now. Games show here when the guide lists them."), style = secondary)
                else -> {
                    ProgrammeSection(t("Sports on now"), hits(found.onNow), "sports_now", withDay = false, first = firstGame) { hit ->
                        watch(found.onNow.first { it.programme.id == hit.programme.id })
                    }
                    ProgrammeSection(
                        t("Sports later today"), hits(found.later), "sports_later", withDay = false, dayAfterMidnight = true,
                        first = firstGame.takeIf { found.onNow.isEmpty() }, onClick = ::remind,
                    )
                }
            }
        }

        if (text.isNotBlank() && result.channels.isEmpty() && result.programmes.isEmpty() && result.later.isEmpty() && result.archive.isEmpty()) {
            Text(tf("Nothing found for “%s”", text), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
        }
        if (result.channels.isNotEmpty()) {
            Section(t("Channels")) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(result.channels, key = { _, c -> c.id }) { i, c ->
                        FocusSurface(onClick = { play(c) }, modifier = Modifier.width(220.dp).testTag("search_channel_$i")) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                ChannelLogo(c, 44.dp)
                                Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                            }
                        }
                    }
                }
            }
        }
        ProgrammeSection(t("On now & next"), result.programmes, "search_programme", withDay = false) { play(it.channel) }
        ProgrammeSection(t("Later this week"), result.later, "search_later", withDay = true, onClick = ::remind)
        ProgrammeSection(t("Catch-up"), result.archive, "search_archive", withDay = true, onClick = ::playArchive)
        toast?.let { Text(it, modifier = Modifier.testTag("search_toast"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium)) }
    }
    }
    choosing?.let { game ->
        ChoiceDialog(
            t("Choose a channel"), game.channels.map { c -> Choice(c.name, c.stableKey == current?.stableKey) { closeChoice(); play(c) } },
            tag = "sports_channels", onDismiss = ::closeChoice,
        )
        BackHandler { closeChoice() }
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
    first: FocusRequester? = null, onClick: (app.tiviate.data.ProgrammeHit) -> Unit,
) {
    if (hits.isEmpty()) return
    val now = System.currentTimeMillis()
    Section(title) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(hits, key = { _, h -> h.programme.id }) { i, hit ->
                FocusSurface(onClick = { onClick(hit) }, modifier = (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).width(300.dp).testTag("${tag}_$i")) {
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
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
        content()
        androidx.compose.foundation.layout.Spacer(Modifier.height(4.dp))
    }
}

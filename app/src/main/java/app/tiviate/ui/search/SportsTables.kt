package app.tiviate.ui.search

import app.tiviate.ui.theme.backdrop
import app.tiviate.ui.theme.AppTextStyle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Leagues
import app.tiviate.core.sports.TeamSeason
import app.tiviate.data.FollowedTeam
import app.tiviate.data.ScoreSpoilers
import app.tiviate.data.SportsScores
import app.tiviate.data.Standings
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusRoom
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ListFocusRoom
import app.tiviate.ui.components.ScrollText
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.guide.dayLabel
import app.tiviate.ui.player.Choice
import app.tiviate.ui.player.ChoiceDialog
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.launch

/**
 * Sports → Standings: a league's table as ESPN has it (conferences or divisions where it splits them), with the zones
 * (Champions League, relegation) as a coloured edge. OK or hold OK (a long press on phones) on a team follows or unfollows it.
 */
@Composable
fun StandingsScreen(start: String?) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(graph.settings.latest)
    val country = remember { java.util.Locale.getDefault().country }
    val follows = SportsScores.followed(settings)
    // The leagues picked, then the followed teams' own.
    val leagues = remember(settings.sports.sportsLeagues, settings.sports.sportsLeagueOrder, follows) {
        (SportsScores.orderedLeagues(settings, country) + follows.mapNotNull { Leagues.byId(it.league) }).distinct().filter { SportsScores.hasTable(it.id) }
    }
    var league by remember { mutableStateOf(start?.takeIf { s -> leagues.any { it.id == s } } ?: leagues.firstOrNull()?.id) }
    val table by produceState<Standings?>(null, league) {
        value = null
        value = league?.let { graph.scores.standings(it) } ?: Standings(emptyList())
    }
    val followed = follows.mapTo(HashSet()) { Leagues.family(it.league) to it.teamId }
    var menu by remember { mutableStateOf<Standings.Row?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { kotlinx.coroutines.delay(2_500); toast = null } }
    val chip = remember { FocusRequester() }
    val opener = remember { arrayOfNulls<FocusRequester>(1) }
    LaunchedEffect(Unit) { focusSoon(chip) }
    BackHandler(enabled = menu == null) { nav.back() }

    Box(Modifier.fillMaxSize().backdrop().testTag("sports_standings")) {
        Column(Modifier.fillMaxSize().padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, top = Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            app.tiviate.ui.components.ScreenTitle(Icons.Rounded.EmojiEvents, t("Standings"))
            if (leagues.isEmpty()) {
                Text(t("None of your leagues has a table. Pick leagues in Settings → Sports."), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                return@Column
            }
            LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(leagues, key = { it.id }) { l ->
                    app.tiviate.ui.library.Chip(t(l.name), l.id == league, "standings_league_${l.id}", if (l.id == league) Modifier.focusRequester(chip) else Modifier) { league = l.id }
                }
            }
            val tb = table
            when {
                tb == null -> Text(t("Loading…"), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                // New look: the empty state on a panel, not loose on the background.
                tb.groups.isEmpty() -> Text(
                    t("No table for this league yet."),
                    modifier = Modifier.fillMaxWidth().background(Tokens.Surface, androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
                        .border(1.dp, Tokens.TileEdge, androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).padding(24.dp).testTag("standings_empty"),
                    style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize),
                )
                // New look: the table on one card, with what the coloured edges mean under it.
                else -> BoxWithConstraints(
                    Modifier.weight(1f).fillMaxWidth().padding(bottom = Tokens.SafeMargin)
                        .background(Tokens.Surface, RoundedCornerShape(20.dp)).border(1.dp, Tokens.TileEdge, RoundedCornerShape(20.dp)),
                ) {
                    val wide = maxWidth > 640.dp
                    val side = if (wide) 14.dp else 4.dp
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 14.dp)) {
                        tb.groups.forEach { g ->
                            item(key = "h:${g.name}") { TableHeader(g, wide) }
                            items(g.rows, key = { "${g.name}:${it.teamId}" }) { row ->
                                val self = remember { FocusRequester() }
                                val starred = (Leagues.family(league.orEmpty()) to row.teamId) in followed
                                TableRow(row, g, wide, starred, Modifier.focusRequester(self).testTag("standings_row_${row.teamId}")) { opener[0] = self; menu = row }
                            }
                        }
                        val zones = tb.groups.flatMap { it.rows }.mapNotNull { r -> r.zoneColor?.let { c -> r.zone?.takeIf(String::isNotBlank)?.let { it to c } } }.distinct()
                        if (zones.isNotEmpty()) item(key = "zones") { ZoneLegend(zones) }
                    }
                }
            }
        }
        toast?.let { SportsToast(it, Modifier.align(Alignment.BottomCenter)) }
    }
    menu?.let { row ->
        val l = league ?: return@let
        fun close() { menu = null; scope.launch { focusSoon(opener[0] ?: chip) } }
        val on = (Leagues.family(l) to row.teamId) in followed
        ChoiceDialog(
            row.name,
            listOf(
                Choice(if (on) tf("Unfollow %s", row.name) else tf("Follow %s", row.name), false) {
                    close()
                    graph.appScope.launch { toast = if (graph.scores.toggleFollow(l, row.teamId, row.name)) tf("Following %s", row.name) else tf("No longer following %s", row.name) }
                },
                Choice(t("My teams page"), false) { menu = null; nav.push(Screen.MyTeams) },
            ),
            tag = "standings_menu", onDismiss = ::close,
        )
        BackHandler { close() }
    }
}

private val COLUMN = 48.dp

/** What the coloured edges of the table's rows mean (Champions League, relegation), in the league's own words. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ZoneLegend(zones: List<Pair<String, Int>>) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp).testTag("standings_zones"),
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        zones.forEach { (name, color) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Box(Modifier.size(10.dp).background(Color(0xFF000000 or color.toLong()), RoundedCornerShape(3.dp)))
                Text(name, maxLines = 1, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
        }
    }
}

/** Football's tables have neither: no columns of dashes for them. */
private fun Standings.Group.hasStreak() = rows.any { it.streak != null }
private fun Standings.Group.hasLastTen() = rows.any { it.lastTen != null }

@Composable
private fun TableHeader(g: Standings.Group, wide: Boolean) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (g.name.isNotBlank()) Text(g.name, style = AppTextStyle(color = Tokens.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold))
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("#", modifier = Modifier.padding(end = 10.dp).width(34.dp), textAlign = TextAlign.Center, style = headerStyle())
            Text(t("Team"), modifier = Modifier.weight(1f).padding(start = 40.dp), style = headerStyle())
            Cell(t("P"), header = true)
            Cell(t("W"), header = true)
            g.draws?.let { Cell(t(it), header = true) }
            Cell(t("L"), header = true)
            if (wide) Cell(t("+/-"), header = true)
            Cell(t("Pts"), header = true)
            if (wide && g.hasStreak()) Cell(t("Streak"), header = true, width = 64.dp)
            if (wide && g.hasLastTen()) Cell(t("Last 10"), header = true, width = 72.dp)
        }
    }
}

@Composable
private fun TableRow(row: Standings.Row, g: Standings.Group, wide: Boolean, followed: Boolean, modifier: Modifier, onOpen: () -> Unit) {
    FocusSurface(
        onClick = onOpen, onLongClick = onOpen, modifier = modifier.fillMaxWidth(), shape = Tokens.RowShape, scale = 1.01f,
        container = if (followed) Tokens.Selected else Color.Transparent,
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            // The zone (Champions League, relegation) as a coloured edge.
            Box(Modifier.padding(start = 5.dp).width(4.dp).height(26.dp).background(row.zoneColor?.let { Color(0xFF000000 or it.toLong()) } ?: Color.Transparent, RoundedCornerShape(3.dp)))
            Text(
                "${row.position}", textAlign = TextAlign.Center, maxLines = 1,
                modifier = Modifier.padding(start = 9.dp, end = 10.dp).width(34.dp).background(Tokens.Raised, Tokens.PillShape).padding(vertical = 2.dp),
                style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold),
            )
            TeamLogo(row.logo, row.short, 28.dp)
            Row(Modifier.weight(1f).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(row.name, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                if (followed) Icon(Icons.Rounded.Star, contentDescription = t("Following"), tint = Tokens.Selector, modifier = Modifier.size(15.dp))
            }
            Cell(row.played)
            Cell(row.wins)
            if (g.draws != null) Cell(row.draws)
            Cell(row.losses)
            if (wide) Cell(row.diff)
            // The points stand out: they are what the table is read for.
            Text(
                row.points ?: "–", textAlign = TextAlign.Center, maxLines = 1,
                modifier = Modifier.width(COLUMN).padding(horizontal = 3.dp).background(Tokens.Cyan.copy(alpha = 0.16f), Tokens.PillShape).padding(vertical = 2.dp),
                style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.ExtraBold),
            )
            if (wide && g.hasStreak()) Cell(row.streak, width = 64.dp)
            if (wide && g.hasLastTen()) Cell(row.lastTen, width = 72.dp)
            Box(Modifier.width(12.dp))
        }
    }
}

@Composable
private fun Cell(text: String?, header: Boolean = false, bold: Boolean = false, width: Dp = COLUMN) {
    Text(
        text ?: "–", modifier = Modifier.width(width), textAlign = TextAlign.Center, maxLines = 1,
        style = if (header) headerStyle() else AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (bold) FontWeight.ExtraBold else FontWeight.Medium),
    )
}

private fun headerStyle() = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold)

@Composable
internal fun SportsToast(text: String, modifier: Modifier) {
    Text(
        text, modifier = modifier.padding(24.dp).background(Tokens.Raised, Tokens.PillShape).padding(horizontal = 20.dp, vertical = 10.dp).testTag("sports_toast"),
        style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium),
    )
}

/**
 * Sports → My teams page: each followed team's record and place, the table around it, and its games of the next two
 * weeks. OK on a team shows its whole season; hold OK also offers to unfollow it. Add a team from Standings.
 */
@Composable
fun MyTeamsScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(graph.settings.latest)
    val follows = SportsScores.followed(settings)
    // A finished game's score stays hidden with Hide scores on (every game here is a followed team's).
    val hideScores = settings.sports.sportsHideScores != ScoreSpoilers.OFF
    var full by remember { mutableStateOf<Pair<FollowedTeam, TeamSeason>?>(null) }
    var menu by remember { mutableStateOf<Pair<FollowedTeam, TeamSeason?>?>(null) }
    val add = remember { FocusRequester() }
    val opener = remember { arrayOfNulls<FocusRequester>(1) }
    LaunchedEffect(Unit) { focusSoon(add) }
    BackHandler(enabled = full == null && menu == null) { nav.back() }
    fun refocus() { scope.launch { focusSoon(opener[0] ?: add) } }

    Column(Modifier.fillMaxSize().backdrop().padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, top = Tokens.SafeMargin).testTag("sports_my_teams"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            app.tiviate.ui.components.ScreenTitle(Icons.Rounded.Groups, t("My teams"), Modifier.weight(1f))
            ActionButton(t("Add a team"), { nav.push(Screen.Standings(null)) }, Modifier.focusRequester(add), tag = "my_teams_add", icon = Icons.Rounded.Add)
        }
        if (!settings.sports.sportsScores) {
            Text(t("For scores and every game of your leagues, turn on Settings → Sports."), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            return@Column
        }
        if (follows.isEmpty()) {
            Text(t("None yet: add a team from Standings, or hold OK on a game in Sports."), modifier = Modifier.testTag("my_teams_empty"), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            return@Column
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(top = 8.dp, bottom = Tokens.SafeMargin)) {
            items(follows, key = { it.stored }) { team ->
                TeamBlock(team, hideScores, { r -> opener[0] = r }, { season -> season?.let { full = team to it } }) { season -> menu = team to season }
            }
        }
    }
    full?.let { (team, season) ->
        SeasonDialog(team, season, hideScores) { full = null; refocus() }
        BackHandler { full = null; refocus() }
    }
    menu?.let { (team, season) ->
        fun close() { menu = null; refocus() }
        ChoiceDialog(
            team.name,
            listOfNotNull(
                season?.let { s -> Choice(t("Whole season"), false) { menu = null; full = team to s } },
                Choice(tf("Unfollow %s", team.name), false) {
                    close()
                    graph.appScope.launch { graph.scores.toggleFollow(team.league, team.teamId, team.name) }
                },
            ),
            tag = "my_teams_menu", onDismiss = ::close,
        )
        BackHandler { close() }
    }
}

/** A followed team: its name, record and place, the table around it, and its games of the next two weeks (each focusable, to scroll). */
@Composable
private fun TeamBlock(team: FollowedTeam, hideScores: Boolean, onFocusTarget: (FocusRequester) -> Unit, onOpen: (TeamSeason?) -> Unit, onHold: (TeamSeason?) -> Unit) {
    val graph = LocalGraph.current
    val season by produceState<TeamSeason?>(null, team) { value = graph.scores.season(team.league, team.teamId) }
    val table by produceState<Standings?>(null, team) { value = if (SportsScores.hasTable(team.league)) graph.scores.standings(team.league) else null }
    val league = Leagues.byId(team.league)
    val own = season?.games?.flatMap { listOfNotNull(it.home, it.away) }?.firstOrNull { it.id == team.teamId }
    val place = table?.find(team.teamId)
    val now = System.currentTimeMillis()
    val next = season?.games.orEmpty().filter { it.state != GameState.POST && it.startMs < now + 14 * 24 * 3_600_000L }.sortedBy { it.startMs }.take(8)
    val header = remember { FocusRequester() }
    @Composable
    fun Team(modifier: Modifier) = FocusSurface(
        onClick = { onFocusTarget(header); onOpen(season) }, onLongClick = { onFocusTarget(header); onHold(season) },
        modifier = modifier.focusRequester(header).testTag("my_team_${team.teamId}"), shape = Tokens.RowShape, container = Tokens.Raised, edge = Tokens.TileEdge,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TeamLogo(own?.logo ?: place?.let { (g, i) -> g.rows[i].logo }, own?.short ?: team.name, 48.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ScrollText(team.name, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Bold))
                    Text(league?.name?.let(::t) ?: if (season == null) t("Loading…") else "", maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                }
            }
            val facts = if (hideScores) emptyList() else listOfNotNull(season?.record, season?.standing)
            if (facts.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                facts.forEach { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.background(Tokens.Cyan.copy(alpha = 0.14f), Tokens.PillShape).padding(horizontal = 10.dp, vertical = 3.dp), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold)) }
            }
            Text(t("Whole season"), style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
        }
    }
    @Composable
    fun Table(modifier: Modifier) {
        // The table around the team: five places, two above and two below it where there are.
        if (!hideScores) place?.let { (g, i) ->
            val rows = (i - 2).coerceIn(0, (g.rows.size - 5).coerceAtLeast(0)).let { from -> g.rows.subList(from, (from + 5).coerceAtMost(g.rows.size)) }
            Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                rows.forEach { r ->
                    val us = r.teamId == team.teamId
                    Row(Modifier.fillMaxWidth().background(if (us) Tokens.Selected else Color.Transparent, Tokens.SmallShape).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(4.dp).height(18.dp).background(r.zoneColor?.let { Color(0xFF000000 or it.toLong()) } ?: Color.Transparent))
                        Text("${r.position}", modifier = Modifier.padding(start = 8.dp).width(28.dp), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
                        Text(r.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = if (us) Tokens.Cyan else Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = if (us) FontWeight.Bold else FontWeight.Medium))
                        Text(listOfNotNull(r.played?.let { tf("%s played", it) }, r.points?.let { tf("%s pts", it) }).joinToString("  ·  "), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    }
                }
            }
        }
    }
    @Composable
    fun Next() = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            season == null -> Unit
            next.isEmpty() -> Text(t("No games in the next two weeks."), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            else -> next.forEach { g ->
                androidx.compose.runtime.key(g.id) {
                    val self = remember { FocusRequester() }
                    GameLine(g, team.teamId, hideScores, Modifier.focusRequester(self), { onFocusTarget(self); onOpen(season) }) { onFocusTarget(self); onHold(season) }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().background(Tokens.Surface, RoundedCornerShape(22.dp)).border(1.dp, Tokens.TileEdge, RoundedCornerShape(22.dp)).padding(16.dp)) {
        if (maxWidth > 760.dp) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Team(Modifier.width(250.dp))
            if (!hideScores && place != null) Table(Modifier.weight(0.8f))
            Box(Modifier.weight(1f)) { Next() }
        } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Team(Modifier.fillMaxWidth())
            Table(Modifier.fillMaxWidth())
            Next()
        }
    }
}

/** One of a team's games: day and time, the other side (vs at home, at away), and the result or state. */
@Composable
private fun GameLine(g: Game, teamId: String, hideScore: Boolean, modifier: Modifier, onClick: () -> Unit, onHold: () -> Unit) {
    val home = g.home?.id == teamId
    val us = if (home) g.home else g.away
    val them = if (home) g.away else g.home
    val vs = them?.let { if (home) tf("vs %s", it.name) else tf("at %s", it.name) } ?: g.title
    val now = System.currentTimeMillis()
    val result = when {
        g.state == GameState.POST && hideScore -> t("Score hidden")
        g.state == GameState.POST -> {
            val letter = when { us?.winner == true -> t("W"); them?.winner == true -> t("L"); else -> t("D") }
            listOfNotNull(letter, if (us?.score != null && them?.score != null) "${us.score}–${them.score}" else null).joinToString(" ")
        }
        g.state == GameState.LIVE -> if (hideScore) t("Live") else g.status ?: t("Live")
        else -> null
    }
    FocusSurface(onClick = onClick, onLongClick = onHold, modifier = modifier.fillMaxWidth(), shape = Tokens.RowShape, scale = 1.01f, edge = Tokens.TileEdge) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            them?.let { TeamLogo(it.logo, it.short, 30.dp) }
            Column(Modifier.weight(1f)) {
                Text(
                    dayLabel(g.startMs, now) + if (g.timeValid) " · " + formatTime(g.startMs) else "", maxLines = 1,
                    style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                )
                ScrollText(vs, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
            }
            result?.let { StatusPill(g.state, it) }
        }
    }
}

/** Hold OK on a team (My teams): every game of its season, opened at the next one. */
@Composable
private fun SeasonDialog(team: FollowedTeam, season: TeamSeason, hideScores: Boolean, onClose: () -> Unit) {
    val games = remember(season) { season.games.sortedBy { it.startMs } }
    val next = games.indexOfFirst { it.state != GameState.POST }.let { if (it < 0) games.size - 1 else it }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (next - 2).coerceAtLeast(0))
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (games.isNotEmpty()) focusSoon(first) }
    app.tiviate.ui.organise.DialogFrame(tf("%s · Season", team.name), "my_team_season", width = 760, onDismiss = onClose) {
        if (games.isEmpty()) Text(t("No games for this team yet."), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
        LazyColumn(Modifier.heightIn(max = 460.dp), state = list, verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = ListFocusRoom) {
            itemsIndexed(games, key = { _, g -> g.id }) { i, g ->
                GameLine(g, team.teamId, hideScores, if (i == next) Modifier.focusRequester(first) else Modifier, {}, {})
            }
        }
    }
}

package app.tiviate.ui.search

import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.components.FocusRoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.core.match.Seen
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Side
import app.tiviate.data.BoardGame
import app.tiviate.data.GameChannel
import app.tiviate.data.ScoreSpoilers
import app.tiviate.data.SportsBoard
import app.tiviate.data.SportsDay
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.guide.dayLabel
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens

/**
 * Scores and fixtures above the guide's own rows: My teams (yesterday to tomorrow), the day tabs, then a row per league
 * ([board] null: still loading). [first] goes on the first card and [todayTab] on the Today tab; OK on a card calls
 * [onOk], a held OK (a long press on phones) [onHold].
 */
@Composable
internal fun SportsBoardRows(
    board: SportsBoard?, day: SportsDay, onDay: (SportsDay) -> Unit, first: FocusRequester?, todayTab: FocusRequester,
    onOk: (BoardGame) -> Unit, onHold: (BoardGame) -> Unit,
    /** The card that has the focus, to give it back when a dialog it opened closes. */
    onCardFocused: (FocusRequester) -> Unit = {},
    /** Spoiler-free: the cards whose score stays hidden. */
    hidden: (BoardGame) -> Boolean = { false },
    /** The game whose card has the focus (Preview on focus). */
    onGameFocused: (BoardGame) -> Unit = {},
) {
    val secondary = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)
    if (board != null && board.mine.isNotEmpty()) {
        Section(t("My teams")) { GameRow(board.mine, "sports_mine", mine = true, first, onOk, onHold, onCardFocused, hidden, onGameFocused) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SportsDay.entries.forEach { d -> DayTab(d, d == day, if (d == SportsDay.TODAY) Modifier.focusRequester(todayTab) else Modifier) { onDay(d) } }
    }
    when {
        board == null -> Text(t("Loading…"), style = secondary)
        board.leagues.isEmpty() -> Text(t("No games in your leagues on this day."), modifier = Modifier.testTag("sports_day_empty"), style = secondary)
    }
    if (board?.failed == true) {
        Text(t("Scores couldn't be updated. Showing the last ones."), modifier = Modifier.testTag("sports_scores_error"), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize))
    }
    board?.leagues?.forEachIndexed { i, (league, games) ->
        // A row keeps its cards, and the focus, when its league goes live and moves up.
        key(league.id) {
            Section(t(league.name)) { GameRow(games, "sports_game", mine = false, first.takeIf { i == 0 && board.mine.isEmpty() }, onOk, onHold, onCardFocused, hidden, onGameFocused) }
        }
    }
}

/** The sides as cards show them: home first for football and cricket, away first otherwise (US sports, fight cards). */
internal fun sides(g: BoardGame): List<Side> = listOfNotNull(g.game.home, g.game.away).let { if (g.league.homeFirst) it else it.reversed() }

/** "Etihad Airways Abu Dhabi Grand Prix · Race", with the session in the viewer's language. */
internal fun eventName(game: Game): String =
    if (" · " in game.title) game.title.substringBeforeLast(" · ") + " · " + t(game.title.substringAfterLast(" · ")) else game.title

/** "Arsenal v Chelsea" (home first), "Saints at Bengals" (away at home), or an event's own name: reminders and the hold menu. */
internal fun gameName(g: BoardGame): String {
    val home = g.game.home
    val away = g.game.away
    return when {
        g.league.event || home == null || away == null -> eventName(g.game)
        g.league.homeFirst -> tf("%s v %s", home.name, away.name)
        else -> tf("%s at %s", away.name, home.name)
    }
}

/** Spoiler-free: a started game's score stays hidden, for every game or the followed teams', until [revealed] has it. */
internal fun scoreHidden(g: BoardGame, mode: ScoreSpoilers, revealed: Set<String>): Boolean =
    g.game.state != GameState.PRE && g.game.id !in revealed && when (mode) {
        ScoreSpoilers.OFF -> false
        ScoreSpoilers.ALL -> true
        ScoreSpoilers.FOLLOWED -> g.followed.isNotEmpty()
    }

/** "SHOWING IT · Beacon Sports" or "MAYBE · Aurora News". */
internal fun channelLabel(c: GameChannel): String = (if (c.seen == Seen.SURE) t("SHOWING IT") else t("MAYBE")) + " · " + c.channel.name

@Composable
private fun GameRow(
    games: List<BoardGame>, tag: String, mine: Boolean, first: FocusRequester?, onOk: (BoardGame) -> Unit, onHold: (BoardGame) -> Unit,
    onCardFocused: (FocusRequester) -> Unit,
    hidden: (BoardGame) -> Boolean,
    onGameFocused: (BoardGame) -> Unit,
) {
    LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(games, key = { _, g -> g.game.id }) { i, g ->
            val self = remember { FocusRequester() }
            GameCard(
                g, mine, hidden(g),
                (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).focusRequester(self)
                    .onFocusChanged { if (it.isFocused) { onCardFocused(self); onGameFocused(g) } }.testTag("${tag}_${g.game.id}"),
                { onOk(g) }, { onHold(g) },
            )
        }
    }
}

@Composable
private fun DayTab(day: SportsDay, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    FocusSurface(
        onClick = onClick, modifier = modifier.testTag("sports_day_${day.name.lowercase()}"), shape = Tokens.PillShape,
        container = if (selected) Tokens.Selected else Tokens.Surface, scale = 1.05f,
    ) {
        Text(
            day.label, modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            style = TextStyle(color = if (selected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
        )
    }
}

/** Text only: the league and the clock (or kick-off), the two sides with their scores (or the event's name), and where it's on. */
@Composable
private fun GameCard(g: BoardGame, mine: Boolean, hideScore: Boolean, modifier: Modifier, onOk: () -> Unit, onHold: () -> Unit) {
    val game = g.game
    val time = if (game.timeValid) formatTime(game.startMs) else game.status.orEmpty()
    val status = when (game.state) {
        // Spoiler-free: the feed's own text can tell the score ("Ind won by 5 wkts", "need 30 runs").
        GameState.LIVE -> if (hideScore) t("Live") else game.status ?: t("Live")
        GameState.POST -> if (hideScore) t("Score hidden") else game.status
        // Kick-off in local time; with its day in My teams (three days) and for a tournament (all day).
        GameState.PRE -> when {
            game.allDay -> dayLabel(g.dayMs, System.currentTimeMillis())
            mine -> dayLabel(g.dayMs, System.currentTimeMillis()) + " " + time
            else -> time
        }
    }
    val where = when {
        game.state == GameState.POST || !game.timeValid -> null
        g.channels.isEmpty() -> t("Not on your channels")
        else -> channelLabel(g.channels.first()) + if (g.channels.size > 1) " +${g.channels.size - 1}" else ""
    }
    FocusSurface(onClick = onOk, onLongClick = onHold, modifier = modifier.width(300.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                listOfNotNull(t(g.league.name), status).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = if (game.state == GameState.LIVE) Tokens.Live else Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
            )
            val sides = sides(g)
            if (sides.size == 2) {
                sides.forEach { SideLine(it, withScore = game.state != GameState.PRE && !hideScore) }
            } else {
                Text(eventName(game), maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
            }
            where?.let {
                val sure = g.channels.firstOrNull()?.seen == Seen.SURE
                Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (sure) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
        }
    }
}

@Composable
private fun SideLine(side: Side, withScore: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            side.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (side.winner && withScore) FontWeight.Bold else FontWeight.Medium),
        )
        if (withScore) side.score?.let { Text(it, maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold)) }
    }
}

/**
 * A game's page (hold OK → Game details, an imd-tv idea): its moments, line-ups, form and the league table, loaded now.
 * With its score hidden (spoiler-free) the moments and the table, which tell it, are left out.
 */
@Composable
internal fun GameDetailsDialog(g: BoardGame, scoreHidden: Boolean, onClose: () -> Unit) {
    val graph = app.tiviate.ui.LocalGraph.current
    val details by androidx.compose.runtime.produceState<app.tiviate.data.GameDetails?>(null, g.game.id) { value = graph.scores.details(g.game) ?: app.tiviate.data.GameDetails() }
    val lines = details?.let { d ->
        buildList {
            if (!scoreHidden && d.moments.isNotEmpty()) {
                add(true to t("Moments"))
                d.moments.forEach { add(false to listOf(it.clock, t(it.kind), it.text).filter(String::isNotEmpty).joinToString("  ·  ")) }
            }
            if (d.lineUps.isNotEmpty()) {
                add(true to t("Line-ups"))
                d.lineUps.forEach { (team, players) -> add(false to "$team: ${players.joinToString(", ")}") }
            }
            if (d.form.isNotEmpty()) {
                add(true to t("Recent form"))
                d.form.forEach { (team, results) -> add(false to "$team: $results") }
            }
            if (!scoreHidden && d.table.isNotEmpty()) {
                add(true to t("Table"))
                d.table.forEach { add(false to tf("%d. %s · %d played · %d pts", it.position, it.team, it.played, it.points)) }
            }
        }
    }
    app.tiviate.ui.organise.DialogFrame(gameName(g), "game_details", width = 760, onDismiss = onClose) {
        when {
            lines == null -> Text(t("Loading…"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            lines.isEmpty() -> Text(t("No details for this game yet."), modifier = Modifier.testTag("game_details_empty"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            else -> {
                if (scoreHidden) Text(t("Score hidden: the moments and the table are left out."), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(lines.size) { i ->
                        val (heading, text) = lines[i]
                        // Rows take the focus so the remote scrolls the page.
                        FocusSurface(onClick = {}, modifier = Modifier.fillMaxWidth().testTag("game_details_$i"), shape = Tokens.SmallShape, scale = 1.0f) {
                            Text(
                                text, modifier = Modifier.padding(horizontal = 12.dp, vertical = if (heading) 10.dp else 6.dp),
                                style = TextStyle(color = if (heading) Tokens.Cyan else Tokens.Text, fontSize = if (heading) Tokens.BodySize else Tokens.CaptionSize, fontWeight = if (heading) FontWeight.SemiBold else FontWeight.Normal),
                            )
                        }
                    }
                }
            }
        }
    }
}

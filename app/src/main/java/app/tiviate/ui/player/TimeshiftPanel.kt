package app.tiviate.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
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
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.core.catchup.Catchup
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One channel's programmes, opened with Right in the player: what aired (↺ when the provider keeps an
 * archive), what is on now and what is next. Up/Down choose, OK plays, Left or Back closes.
 */
@Composable
fun TimeshiftPanel(
    channel: ChannelEntity?,
    programmes: List<ProgrammeEntity>,
    now: Long,
    selected: Int,
    onMove: (Int) -> Unit,
    onPlay: (ProgrammeEntity) -> Unit,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val state = rememberLazyListState()
    // The remote's own key repeat barely arrives here, so holding Up/Down is repeated here instead:
    // the chosen row moves on its own while the key is held, faster the longer it is held.
    val scope = rememberCoroutineScope()
    var holding by remember { mutableStateOf<Job?>(null) }
    val place = remember { mutableIntStateOf(selected) }
    LaunchedEffect(selected) { place.intValue = selected }
    fun move(delta: Int) {
        val next = place.intValue + delta
        if (next in programmes.indices) {
            place.intValue = next
            onMove(next)
        }
    }
    fun startHold(delta: Int) {
        move(delta)
        holding?.cancel()
        holding = scope.launch {
            delay(450)
            var every = 150L
            while (true) {
                move(delta)
                delay(every)
                every = (every * 3 / 4).coerceAtLeast(55)
            }
        }
    }
    LaunchedEffect(channel?.stableKey) { if (channel != null) focusSoon(focus) }
    LaunchedEffect(selected) {
        // Keep the chosen row on screen at once: while a hold is stepping through the list, an
        // animation that keeps being restarted would fall behind and leave the row off screen.
        if (selected in programmes.indices) state.scrollToItem(selected)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Tokens.ScrimSoft)
            .testTag("timeshift_panel")
            .focusRequester(focus)
            .onPreviewKeyEvent { e ->
                when (e.key) {
                    Key.DirectionUp, Key.DirectionDown -> {
                        val delta = if (e.key == Key.DirectionUp) -1 else 1
                        when (e.type) {
                            KeyEventType.KeyDown -> {
                                // The repeats the system sends are ignored: the hold below does the stepping.
                                if (e.nativeKeyEvent.repeatCount == 0) startHold(delta)
                                true
                            }
                            KeyEventType.KeyUp -> { holding?.cancel(); holding = null; true }
                            else -> true
                        }
                    }
                    Key.DirectionLeft, Key.DirectionRight -> {
                        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionLeft) onClose()
                        true
                    }
                    Key.Enter, Key.DirectionCenter -> {
                        if (e.type == KeyEventType.KeyDown) programmes.getOrNull(place.intValue)?.let(onPlay)
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Column(
            Modifier
                .width(460.dp)
                .fillMaxHeight()
                .background(Tokens.Surface)
                .padding(top = 28.dp, bottom = 20.dp),
        ) {
            Text(
                channel?.name ?: t("This channel"),
                style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Text(
                t("Catch-up and what's next"),
                style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 12.dp),
            )
            if (programmes.isEmpty()) {
                Text(
                    t("No programme information"),
                    style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize),
                    modifier = Modifier.padding(20.dp),
                )
            } else {
                LazyColumn(
                    state = state,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    itemsIndexed(programmes, key = { _, p -> p.id }) { i, p ->
                        val live = p.startMs <= now && now < p.stopMs
                        val replay = Catchup.available(channel?.catchupType, channel?.catchupSource, channel?.catchupDays, p.startMs, p.stopMs, now)
                        val chosen = i == selected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (chosen) Tokens.Raised else Color.Transparent, Tokens.SmallShape)
                                .then(if (chosen) Modifier.border(1.dp, Tokens.Selector.copy(alpha = 0.45f), Tokens.SmallShape) else Modifier)
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                formatTime(p.startMs),
                                modifier = Modifier.width(52.dp),
                                style = TextStyle(
                                    color = if (live) Tokens.Cyan else Tokens.TextSecondary,
                                    fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            if (replay) Icon(Icons.Rounded.History, contentDescription = t("Catch-up"), tint = Tokens.Cyan, modifier = Modifier.size(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    p.title,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        color = if (p.stopMs <= now && !chosen) Tokens.TextSecondary else Tokens.Text,
                                        fontSize = Tokens.BodySize,
                                        fontWeight = if (live || chosen) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                )
                                if (live) Text(t("On now"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize))
                                else if (p.startMs > now) Text(t("Next"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                            }
                        }
                    }
                }
            }
            Text(
                t("OK watches it again · Left or Back closes"),
                style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp),
            )
        }
    }
}

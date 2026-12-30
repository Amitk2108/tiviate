package app.tiviate.ui.player

import app.tiviate.ui.theme.AppTextStyle
import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import app.tiviate.AppGraph
import app.tiviate.data.Parental
import app.tiviate.data.PlaylistChannel
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.db.accountKey
import app.tiviate.data.sync.HttpClients
import app.tiviate.player.StreamType
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

private const val TILES = 4

enum class TileMove { LEFT, RIGHT, UP, DOWN }

/**
 * 2 × 2, one big and three small, two side by side (Reddit, dberthia: more layouts), one big and two small, or a small
 * picture over a big one (D#122; IPTVnator's floating window). [tiles]: how many play; the others stay closed.
 */
internal enum class MultiLayout(val tiles: Int) { GRID(4), BIG(4), TWO(2), BIG_TWO(3), PIP(2) }

/** The layout chosen in Settings: [name] for the newer ones, else the two switches older versions kept. */
internal fun multiLayout(big: Boolean, two: Boolean, name: String = ""): MultiLayout = when {
    name == MultiLayout.BIG_TWO.name -> MultiLayout.BIG_TWO
    name == MultiLayout.PIP.name -> MultiLayout.PIP
    two -> MultiLayout.TWO
    big -> MultiLayout.BIG
    else -> MultiLayout.GRID
}

/** [to] as the three stored settings (two switches for the older layouts, a name for the newer ones). */
internal fun app.tiviate.data.AppSettings.withMultiLayout(to: MultiLayout) = copy(
    multiViewBig = to == MultiLayout.BIG, multiViewTwo = to == MultiLayout.TWO,
    multiViewLayout = if (to == MultiLayout.BIG_TWO || to == MultiLayout.PIP) to.name else "",
)

internal fun multiViewMove(selected: Int, move: TileMove, big: Boolean): Int = multiViewMove(selected, move, if (big) MultiLayout.BIG else MultiLayout.GRID)

/** The tile the D-pad moves to: in 2 × 2, with one big tile (0) left and three small (1-3) down the right, or two side by side. */
internal fun multiViewMove(selected: Int, move: TileMove, layout: MultiLayout): Int = when (layout) {
    MultiLayout.BIG -> when (move) {
        TileMove.LEFT -> 0
        TileMove.RIGHT -> if (selected == 0) 1 else selected
        TileMove.UP -> if (selected >= 2) selected - 1 else selected
        TileMove.DOWN -> if (selected in 1..2) selected + 1 else selected
    }
    MultiLayout.TWO, MultiLayout.PIP -> when (move) {
        TileMove.LEFT -> 0
        TileMove.RIGHT -> 1
        TileMove.UP, TileMove.DOWN -> selected
    }
    MultiLayout.BIG_TWO -> when (move) {
        TileMove.LEFT -> 0
        TileMove.RIGHT -> if (selected == 0) 1 else selected
        TileMove.UP -> if (selected == 2) 1 else selected
        TileMove.DOWN -> if (selected == 1) 2 else selected
    }
    MultiLayout.GRID -> when (move) {
        TileMove.LEFT -> if (selected % 2 == 1) selected - 1 else selected
        TileMove.RIGHT -> if (selected % 2 == 0) selected + 1 else selected
        TileMove.UP -> if (selected >= 2) selected - 2 else selected
        TileMove.DOWN -> if (selected < 2) selected + 2 else selected
    }
}

/**
 * Up to four channels at once (2 × 2, or one big and three small: Settings → Playback). The selected tile has the sound and a yellow frame. Remote: the
 * D-pad picks a tile, OK chooses its channel, Back shows the selected one fullscreen. Touch: tap a tile to
 * select it, tap it again to choose its channel. Each tile is a small player of its own (at most 720p, so
 * low-end TVs keep up); each one uses one of the provider's connections.
 */
@Composable
fun MultiViewScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val tiles = remember { mutableStateListOf<TileChoice?>(*arrayOfNulls(TILES)) }
    var selected by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    val root = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    // Each provider account's max_connections, asked once per visit.
    val limits = remember { mutableMapOf<String, Int?>() }
    // One pick at a time, each counting the ones before it (asking a limit can take seconds); a newer pick or
    // Empty for a tile replaces one still waiting.
    val pickLock = remember { Mutex() }
    val picks = remember { arrayOfNulls<Job>(TILES) }
    val layout by produceState(MultiLayout.GRID) { graph.settings.screenSettings.collect { value = multiLayout(it.multiViewBig, it.multiViewTwo, it.multiViewLayout) } }
    // Layouts with a main picture: a small one's channel can swap into it.
    val big = layout == MultiLayout.BIG || layout == MultiLayout.BIG_TWO || layout == MultiLayout.PIP
    // Sound off for every tile (IPTV Deck's Mute all); otherwise the selected tile is heard.
    var muted by remember { mutableStateOf(false) }
    val playlistUa by produceState<String?>(null) {
        value = graph.settings.settings.first().activePlaylistId?.let { graph.playlists.get(it)?.userAgent }
    }

    // The channel on screen starts in the first tile (from the playlist it was playing from); the main player rests meanwhile.
    LaunchedEffect(Unit) {
        val current = graph.player.current.value
        val from = graph.player.playingFrom.value
        graph.player.stop()
        if (tiles[0] == null && current != null) {
            val playing = from ?: graph.playlists.get(current.playlistId)?.let { PlaylistChannel(current, it) }
            tiles[0] = TileChoice(current, playing, from?.let { tf("Playing from %s", it.playlist.name) })
        }
        // Ask Tiviate → "show these together": the channels it found, tile by tile (within the account's connections).
        graph.multiViewChannels.value.takeIf { it.isNotEmpty() }?.let { chosen ->
            graph.multiViewChannels.value = emptyList()
            chosen.take(TILES).forEachIndexed { i, ch -> tiles[i] = withinLimit(graph, ch, tiles.filterIndexed { j, _ -> j < i }.filterNotNull(), limits) }
        }
        // Sports → Watch in multi-view: the game's channel in the next tile (within the account's connections).
        graph.multiViewExtra.value?.let { extra ->
            graph.multiViewExtra.value = null
            if (extra.stableKey != current?.stableKey || extra.playlistId != current?.playlistId) {
                tiles[1] = withinLimit(graph, extra, tiles.filterIndexed { i, _ -> i != 1 }.filterNotNull(), limits)
            }
        }
        // Retried until it takes: Compose 1.11 doesn't throw for a target not laid out yet, so focusSoon stopped at its
        // first try and OK right after opening did nothing until an arrow was pressed. The root is a plain focus target.
        repeat(60) { if (root.tryFocus()) return@LaunchedEffect; delay(16) }
    }
    if (LocalFormFactor.current == FormFactor.PHONE) {
        DisposableEffect(Unit) {
            val activity = context as? Activity
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            onDispose { activity?.let { app.tiviate.ui.phone.Rotation.free(it) } }
        }
    }
    // Back: the selected channel fullscreen (the main player takes over).
    fun leave() {
        val channel = (tiles[selected] ?: tiles.firstOrNull { it != null })?.picked
        nav.back()
        channel?.let { graph.player.tune(it, playlistUa) }
    }
    BackHandler(enabled = !picking) { leave() }
    // One big and three small: a small tile's channel swaps into the big one (an imd-tv idea). Also straight from the
    // tile: hold OK, or on a touch screen a double tap or a long press (discussion #122, AlexYangYH).
    fun makeMain(i: Int): Boolean {
        if (!big || i == 0 || tiles[i] == null) return false
        val small = tiles[i]
        tiles[i] = tiles[0]
        tiles[0] = small
        selected = 0
        return true
    }
    val okPress = remember { app.tiviate.ui.components.LongPressDetector() }

    Column(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).testTag("multiview_screen")
            .focusRequester(root)
            .onKeyEvent { e ->
                if (picking) return@onKeyEvent false
                val code = e.nativeKeyEvent.keyCode
                if (code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER) {
                    when (okPress.onKey(e.nativeKeyEvent)) {
                        app.tiviate.ui.components.KeyAction.Short -> picking = true
                        app.tiviate.ui.components.KeyAction.Long -> if (!makeMain(selected)) picking = true
                        app.tiviate.ui.components.KeyAction.None -> Unit
                    }
                    return@onKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (code) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { selected = multiViewMove(selected, TileMove.LEFT, layout); true }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { selected = multiViewMove(selected, TileMove.RIGHT, layout); true }
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> { selected = multiViewMove(selected, TileMove.UP, layout); true }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> { selected = multiViewMove(selected, TileMove.DOWN, layout); true }
                    else -> false
                }
            }
            .focusable(),
    ) {
        @Composable
        fun tile(i: Int, modifier: Modifier) = Tile(
            choice = tiles[i], index = i, selected = i == selected, sound = i == selected && !muted, http = graph.http,
            overlay = layout == MultiLayout.PIP && i == 1,
            modifier = modifier.pointerInput(i) {
                detectTapGestures(onDoubleTap = { makeMain(i) }, onLongPress = { makeMain(i) }) { if (selected == i) picking = true else selected = i }
            },
        )
        if (layout == MultiLayout.TWO) {
            // Two side by side: tiles 2 and 3 stay closed (no players, no connections).
            Row(Modifier.fillMaxSize().testTag("multiview_two")) {
                for (i in 0 until 2) tile(i, Modifier.weight(1f).fillMaxSize())
            }
        } else if (layout == MultiLayout.BIG_TWO) {
            Row(Modifier.fillMaxSize().testTag("multiview_big_two")) {
                tile(0, Modifier.weight(2f).fillMaxSize())
                Column(Modifier.weight(1f).fillMaxSize()) { for (i in 1 until 3) tile(i, Modifier.weight(1f).fillMaxWidth()) }
            }
        } else if (layout == MultiLayout.PIP) {
            // A small picture in the corner of a big one.
            Box(Modifier.fillMaxSize().testTag("multiview_pip")) {
                tile(0, Modifier.fillMaxSize())
                tile(
                    1,
                    Modifier.align(Alignment.BottomEnd).padding(24.dp)
                        .fillMaxWidth(0.3f).aspectRatio(16f / 9f).background(androidx.compose.ui.graphics.Color.Black),
                )
            }
        } else if (big) {
            Row(Modifier.fillMaxSize().testTag("multiview_big")) {
                tile(0, Modifier.weight(3f).fillMaxSize())
                Column(Modifier.weight(1f).fillMaxSize()) { for (i in 1 until TILES) tile(i, Modifier.weight(1f).fillMaxWidth()) }
            }
        } else {
            for (row in 0 until 2) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    for (col in 0 until 2) tile(row * 2 + col, Modifier.weight(1f).fillMaxSize())
                }
            }
        }
    }
    if (tiles.all { it == null } && !picking) {
        Box(Modifier.fillMaxSize().padding(bottom = 22.dp), contentAlignment = Alignment.BottomCenter) {
            Text(
                t("OK: choose a channel for the selected tile"),
                modifier = Modifier.background(Tokens.Raised, Tokens.PillShape).border(1.dp, Tokens.TileEdge, Tokens.PillShape).padding(horizontal = 20.dp, vertical = 9.dp),
                style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium),
            )
        }
    }
    if (picking) {
        // Reddit (Tiareid1): thousands of channels in one list, from which playlist? The list opens on all channels of
        // the tile's playlist as before; Back goes up to that playlist's groups, then to the playlists.
        var at by remember(selected) { mutableStateOf<PickAt?>(null) }
        LaunchedEffect(selected) {
            val pid = tiles[selected]?.picked?.playlistId ?: graph.settings.settings.first().activePlaylistId
            at = pid?.let { graph.playlists.get(it) }?.let { PickAt.Channels(it, null) }
        }
        val playlists by produceState(emptyList<PlaylistEntity>()) { value = graph.playlists.playlists.first().filter { it.enabled } }
        // Games on now, each with the channels found for it: from the scores board while scores are on, else the TV guide.
        val live by produceState(emptyList<Pair<String, List<ChannelEntity>>>()) {
            val pid = graph.settings.settings.first().activePlaylistId ?: return@produceState
            value = runCatching {
                graph.scores.board(pid, app.tiviate.data.SportsDay.TODAY)?.let { b ->
                    (b.mine + b.leagues.flatMap { it.second }).distinctBy { it.game.id }
                        .filter { it.game.state == app.tiviate.core.sports.GameState.LIVE && it.channels.isNotEmpty() }
                        .map { app.tiviate.ui.search.gameName(it) to it.channels.map { c -> c.channel } }
                } ?: graph.channels.sports(pid).onNow.map { it.programme.title to it.channels }
            }.getOrDefault(emptyList())
        }
        val list by produceState<List<Any>>(emptyList(), at) {
            value = when (val a = at) {
                null, PickAt.LiveNow -> emptyList()
                PickAt.Playlists -> playlists
                is PickAt.Groups -> graph.channels.groups(a.playlist.id).first()
                is PickAt.Channels -> if (a.group == null) graph.db.channels().allInPlaylist(a.playlist.id).filter { !it.hidden }
                    else graph.channels.list(a.playlist.id, app.tiviate.data.Category.Group(a.group))
            }
        }
        val channels = list.filterIsInstance<ChannelEntity>()
        fun up() {
            at = when (val a = at) {
                PickAt.LiveNow -> tiles[selected]?.picked?.playlistId?.let { id -> playlists.firstOrNull { it.id == id } }?.let { PickAt.Channels(it, null) }
                    ?: playlists.firstOrNull { p -> p.id == graph.settings.latest.activePlaylistId }?.let { PickAt.Channels(it, null) }
                is PickAt.Channels -> PickAt.Groups(a.playlist)
                is PickAt.Groups -> if (playlists.size > 1) PickAt.Playlists else null
                else -> null
            }
            if (at == null) { picking = false; root.requestFocusSafely() }
        }
        var firstChannel = 0
        fun pickChannel(c: ChannelEntity) {
            val slot = selected
            picking = false
            root.requestFocusSafely()
            picks[slot]?.cancel()
            picks[slot] = scope.launch {
                pickLock.withLock {
                    val choice = withinLimit(graph, c, tiles.filterIndexed { i, _ -> i != slot }.filterNotNull(), limits)
                    ensureActive() // replaced meanwhile
                    tiles[slot] = choice
                }
            }
        }
        ChoiceDialog(
            listOfNotNull(
                tf("Tile %d", selected + 1),
                t("Live now").takeIf { at == PickAt.LiveNow },
                (at as? PickAt.Groups)?.playlist?.name ?: (at as? PickAt.Channels)?.playlist?.name,
                (at as? PickAt.Channels)?.let { it.group ?: t("All channels") },
            ).joinToString(" · "),
            buildList {
                // The layout from here too, not only in Settings: on the list the picker opens with.
                val opening = at.let { it == null || it is PickAt.Channels && it.group == null }
                fun layoutChoice(to: MultiLayout, label: String) = add(Choice(label, false) {
                    graph.appScope.launch { graph.settings.update { it.withMultiLayout(to) } }
                    if (selected >= to.tiles) selected = 0
                    picking = false
                    root.requestFocusSafely()
                })
                if (opening && layout != MultiLayout.GRID) layoutChoice(MultiLayout.GRID, t("Four equal pictures"))
                if (opening && layout != MultiLayout.BIG) layoutChoice(MultiLayout.BIG, t("One big picture and three small"))
                if (opening && layout != MultiLayout.TWO) layoutChoice(MultiLayout.TWO, t("Two pictures side by side"))
                if (opening && layout != MultiLayout.BIG_TWO) layoutChoice(MultiLayout.BIG_TWO, t("One big picture and two small"))
                if (opening && layout != MultiLayout.PIP) layoutChoice(MultiLayout.PIP, t("A small picture over a big one"))
                // The games on now, each with its channels, one step from the list.
                if (opening && live.isNotEmpty()) add(Choice(t("Live now"), false, detail = tf("%d games on now", live.size)) { at = PickAt.LiveNow })
                if (at == PickAt.LiveNow) live.forEach { (game, found) ->
                    found.forEach { c -> add(Choice(c.name, c.id == tiles[selected]?.picked?.id, detail = game) { pickChannel(c) }) }
                }
                if (opening) add(Choice(if (muted) t("Sound on") else t("Sound off"), false) {
                    muted = !muted
                    picking = false
                    root.requestFocusSafely()
                })
                if (big && selected != 0 && tiles[selected] != null) add(Choice(t("Make main picture"), false) {
                    makeMain(selected)
                    picking = false
                    root.requestFocusSafely()
                })
                if (tiles[selected] != null) add(Choice(t("Empty"), false) {
                    picks[selected]?.cancel()
                    tiles[selected] = null; picking = false; root.requestFocusSafely()
                })
                list.filterIsInstance<PlaylistEntity>().forEach { p -> add(Choice(p.name, p.id == tiles[selected]?.picked?.playlistId) { at = PickAt.Groups(p) }) }
                (at as? PickAt.Groups)?.let { g ->
                    add(Choice(t("All channels"), false) { at = PickAt.Channels(g.playlist, null) })
                    list.filterIsInstance<app.tiviate.data.db.CategoryRow>().forEach { r ->
                        add(Choice("${r.shownName} (${r.count})", r.name == tiles[selected]?.picked?.groupName) { at = PickAt.Channels(g.playlist, r.name) })
                    }
                }
                // An empty tile opens on its first channel, not on a layout row above it (OK there changed the layout).
                firstChannel = size
                channels.forEach { c -> add(Choice(c.name, c.id == tiles[selected]?.picked?.id) { pickChannel(c) }) }
            },
            empty = t("Loading channels…"),
            tag = "multiview_picker",
            initial = if (at is PickAt.Channels) firstChannel else 0,
            message = if (at is PickAt.Channels) t("Back: the groups, then your playlists") else if (at == PickAt.LiveNow) t("Back: all channels") else null,
            onDismiss = { picking = false },
        )
        BackHandler { up() }
    }
}

/** Where a tile's channel list is: the playlists, a playlist's groups, or a group's channels (null: all of them). */
private sealed interface PickAt {
    data object Playlists : PickAt
    /** The games on now and their channels. */
    data object LiveNow : PickAt
    data class Groups(val playlist: PlaylistEntity) : PickAt
    data class Channels(val playlist: PlaylistEntity, val group: String?) : PickAt
}

/** A tile's channel, the row whose stream it plays (null: none, its account has no free connection) and a note. */
private data class TileChoice(val picked: ChannelEntity, val playing: PlaylistChannel?, val note: String? = null)

/**
 * Keeps the tiles within each provider account's connections (other tiles plus running recordings against
 * max_connections): the channel's own account when it has room, else the same channel from an account that
 * has (when "Play from another playlist" is on), else no stream. Unknown limits never block.
 */
private suspend fun withinLimit(graph: AppGraph, c: ChannelEntity, others: List<TileChoice>, limits: MutableMap<String, Int?>): TileChoice {
    val playlists = graph.db.playlists().all().associateBy { it.id }
    val now = System.currentTimeMillis()
    val recording = graph.db.recordings().observeActive().first().filter { it.status == RecordingStatus.RECORDING && it.stopMs > now }
    val open = others.mapNotNull { it.playing?.playlist?.accountKey } + recording.mapNotNull { playlists[it.playlistId]?.accountKey }
    suspend fun limit(p: PlaylistEntity): Int? =
        if (p.accountKey in limits) limits[p.accountKey]
        else graph.playlists.xtreamAccount(p.id)?.maxConnections?.takeIf { it > 0 }.also { limits[p.accountKey] = it }
    suspend fun free(p: PlaylistEntity) = limit(p)?.let { max -> open.count { it == p.accountKey } < max } ?: true
    val own = playlists[c.playlistId] ?: return TileChoice(c, null)
    if (free(own)) return TileChoice(c, PlaylistChannel(c, own))
    val s = graph.settings.settings.first()
    val copy = if (!s.failoverToOtherPlaylists) null else graph.channels.elsewhere(c)
        .firstOrNull { (graph.player.unlocked.value || !Parental.locked(s, it.channel)) && free(it.playlist) }
    return copy?.let { TileChoice(c, it, tf("Playing from %s", it.playlist.name)) }
        ?: TileChoice(c, null, tf("Connections: %d/%d", open.count { it == own.accountKey }, limit(own) ?: 0))
}

@OptIn(UnstableApi::class)
@Composable
private fun Tile(choice: TileChoice?, index: Int, selected: Boolean, sound: Boolean, http: OkHttpClient, modifier: Modifier, overlay: Boolean = false) {
    val context = LocalContext.current
    val stream = choice?.playing
    var playing by remember { mutableStateOf(false) }
    // Keyed by row: the same stable key from another account is another stream.
    var failed by remember(stream?.channel?.id) { mutableStateOf(false) }
    // The device ran out of video decoders (a TV box often has one or two): no use blaming the provider (Reddit, JoaoMelo71).
    var noDecoder by remember(stream?.channel?.id) { mutableStateOf(false) }
    val player = remember(stream?.channel?.id) {
        stream?.let { tilePlayer(context, http, it.channel.userAgent ?: it.playlist.userAgent ?: app.tiviate.data.stalker.StalkerLinks.userAgent(it.channel.streamUrl) ?: HttpClients.defaultUserAgent, it.channel) }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying; if (isPlaying) failed = false }
            override fun onPlayerError(error: PlaybackException) {
                failed = true
                noDecoder = error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                app.tiviate.data.EventLog.note("Multi-view", "tile ${index + 1} (${choice?.picked?.name}): ${error.errorCodeName}")
            }
            // Live TV never "ends": the provider closed the connection, so open it again.
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) player?.let { it.seekToDefaultPosition(); it.prepare(); it.play() }
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener); player?.release(); playing = false }
    }
    // A tile that failed tries again every few seconds (providers drop extra connections now and then).
    LaunchedEffect(player, failed) {
        if (player != null && failed) { delay(4_000); player.prepare(); player.play() }
    }
    LaunchedEffect(player, sound) { player?.volume = if (sound) 1f else 0f }
    Box(
        modifier.padding(4.dp)
            // New look: an empty tile is a rounded panel with a thin edge (it was plain black); the picked tile's edge is rounded too.
            .then(if (choice == null) Modifier.background(Tokens.Surface, Tokens.SmallShape).border(1.dp, Tokens.TileEdge, Tokens.SmallShape) else Modifier)
            .then(if (selected) Modifier.border(3.dp, Tokens.Selector, Tokens.SmallShape) else Modifier)
            .testTag("multiview_tile_$index")
            .semantics { stateDescription = if (playing) "playing" else "" },
    ) {
        if (player != null) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; setShutterBackgroundColor(android.graphics.Color.BLACK)
                        // A picture over another: video surfaces that overlap draw in no set order unless the upper one says so.
                        if (overlay) (videoSurfaceView as? android.view.SurfaceView)?.setZOrderMediaOverlay(true)
                    }
                },
                update = { it.player = player },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (choice == null) {
            Column(Modifier.align(Alignment.Center).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                val tint = if (selected) Tokens.Selector else Tokens.TextSecondary
                Box(Modifier.background(tint.copy(alpha = 0.14f), androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).padding(12.dp)) {
                    androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Add, contentDescription = null, tint = tint, modifier = Modifier.size(30.dp))
                }
                Text(t("Empty · OK to choose a channel"), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = AppTextStyle(color = if (selected) Tokens.Text else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
            }
            return@Box
        }
        Row(
            Modifier.align(Alignment.TopStart).padding(10.dp).background(Tokens.Scrim, Tokens.PillShape).padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(7.dp),
        ) {
        // The tile whose sound is on says so.
        if (sound) androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = Tokens.Selector, modifier = Modifier.size(16.dp))
        Text(
            when {
                failed && noDecoder -> tf("%s · this device can't play another picture at once", choice.picked.name)
                failed -> tf("%s · can't play (connection limit?)", choice.picked.name)
                else -> listOfNotNull(choice.picked.name, choice.note).joinToString(" · ")
            },
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = AppTextStyle(color = if (selected) Tokens.Selector else Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium),
        )
        }
    }
}

/** A light player for one tile: at most 720p, FFmpeg sound for AC3/DTS, starts at once. */
@OptIn(UnstableApi::class)
private fun tilePlayer(context: Context, http: OkHttpClient, userAgent: String, channel: ChannelEntity): ExoPlayer {
    val network = OkHttpDataSource.Factory(http).setUserAgent(userAgent)
        .setDefaultRequestProperties(channel.requestHeaders())
    val selector = DefaultTrackSelector(context).apply { setParameters(buildUponParameters().setMaxVideoSize(1280, 720)) }
    val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, network))
    app.tiviate.player.DrmSupport.of(channel)?.let { spec -> val manager = app.tiviate.player.DrmSupport.sessionManager(spec, network); sources.setDrmSessionManagerProvider { manager } }
    return ExoPlayer.Builder(context, DefaultRenderersFactory(context).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true))
        .setMediaSourceFactory(sources)
        .setTrackSelector(selector)
        .build()
        .apply {
            val mime = app.tiviate.player.DrmSupport.mime(channel.manifestType) ?: StreamType.mimeFromUrl(channel.streamUrl)
            setMediaItem(MediaItem.Builder().setUri(channel.streamUrl).setMimeType(mime).build())
            volume = 0f
            playWhenReady = true
            prepare()
        }
}

private fun FocusRequester.requestFocusSafely() { runCatching { requestFocus() } }

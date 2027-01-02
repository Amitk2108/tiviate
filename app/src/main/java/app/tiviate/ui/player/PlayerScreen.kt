package app.tiviate.ui.player

import android.app.Activity
import android.os.Build
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import kotlin.math.roundToInt
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.onPreviewKeyEvent
import android.os.SystemClock
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.compose.collectAsLazyPagingItems
import app.tiviate.data.AppSettings
import app.tiviate.data.Category
import app.tiviate.data.DisplayMode
import app.tiviate.data.PlaylistChannel
import app.tiviate.data.UpDownMode
import app.tiviate.ui.organise.ChannelSheet
import app.tiviate.ui.organise.SheetTarget
import app.tiviate.player.ExternalPlayer
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.LocalScreenActive
import app.tiviate.ui.Screen
import app.tiviate.ui.components.KeyAction
import app.tiviate.ui.components.LongPressDetector
import app.tiviate.ui.theme.Tokens
import kotlin.math.abs
import app.tiviate.ui.t
import app.tiviate.ui.tf

@Composable
fun PlayerScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val vm: PlayerViewModel = viewModel(factory = PlayerViewModel.factory(graph))
    val engine = graph.player.engine
    // On a phone this screen is the sideways fullscreen view; Back and "Exit fullscreen" turn it upright.
    // (Tablets held sideways work like a TV, unless Tiviate's fullscreen button turned the screen.)
    val formFactor = app.tiviate.ui.LocalFormFactor.current
    val phoneFullscreen = (formFactor == app.tiviate.ui.FormFactor.PHONE ||
        (formFactor == app.tiviate.ui.FormFactor.TABLET && app.tiviate.ui.phone.Rotation.buttonFullscreen)) &&
        app.tiviate.ui.phone.Rotation.canTurnUpright(context) // a car screen (GitHub #155) gets the TV's fullscreen
    fun leaveFullscreen() { (context as? Activity)?.let { app.tiviate.ui.phone.Rotation.fullscreen(it, on = false) } }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    // "Screen off" (Reddit, for music channels): black over everything, the sound goes on; the next key or tap undoes it,
    // and that key's release is swallowed too, so the waking press does nothing else.
    var screenOff by remember { mutableStateOf(false) }
    var wakeKey by remember { mutableStateOf<Int?>(null) }
    // While swiping at the side: which (-1 brightness, 1 volume) and how much (0..1), shown in Tiviate's own indicator.
    var sideLevel by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    LaunchedEffect(sideLevel) { if (sideLevel != null) { kotlinx.coroutines.delay(900); sideLevel = null } }

    val playback by engine.state.collectAsStateWithLifecycle()
    // Discussion #167: the size each source played at, for the Sources list (keyed as the player names it).
    LaunchedEffect(playback.channelKey, playback.videoHeight) { playback.channelKey?.takeIf { playback.videoHeight > 0 }?.let { vm.seenHeights[it] = playback.videoHeight } }
    val overlay by vm.overlay.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val category by vm.category.collectAsStateWithLifecycle()
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val hasGuide by remember(playlist?.id) { playlist?.id?.let { graph.db.channels().hasGuide(it) } ?: kotlinx.coroutines.flow.flowOf(false) }
        .collectAsStateWithLifecycle(false)
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val favorites by vm.favoriteKeys.collectAsStateWithLifecycle()
    val catchup by graph.player.catchup.collectAsStateWithLifecycle()
    val customGroups by vm.customGroups.collectAsStateWithLifecycle()
    app.tiviate.ui.guide.FollowCustomGroup(category, customGroups) { vm.selectCategory(it) }
    var sheet by remember { mutableStateOf<SheetTarget?>(null) }
    // The channel menu closed over the channel list: focus goes back to the row it was opened on (it was lost).
    var listRefocus by remember { mutableStateOf(0) }
    var sheetWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(sheet == null) {
        if (sheet != null) sheetWasOpen = true
        else if (sheetWasOpen) { sheetWasOpen = false; if (overlay is Overlay.Panel) listRefocus++ }
    }
    val numberText by vm.numberText.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    val showStats by vm.showStats.collectAsStateWithLifecycle()
    val sleepMinutes by graph.player.sleepMinutes.collectAsStateWithLifecycle()
    // A recording of the channel on screen (REC badge, and "Stop recording" in the options).
    val activeRecordings by remember { graph.db.recordings().observeActive() }.collectAsStateWithLifecycle(emptyList())
    // The channel couldn't play and plays from another playlist: record and "Other player" use the link that works.
    val playingFrom by graph.player.playingFrom.collectAsStateWithLifecycle()
    val sourceCount by vm.sourceCount.collectAsStateWithLifecycle()
    val served = playingFrom?.channel
    val recordingNow = current?.let { c ->
        activeRecordings.firstOrNull { r ->
            r.status == app.tiviate.data.db.RecordingStatus.RECORDING && listOfNotNull(c, served).any { r.playlistId == it.playlistId && r.stableKey == it.stableKey }
        }
    }
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(graph.settings.latest)
    val showCatchup = app.tiviate.ui.guide.rememberShowCatchup(playlist?.id, settings.showCatchupGroup)

    val rootFocus = remember { FocusRequester() }
    val okPress = remember { LongPressDetector() }
    val presses = remember { HashMap<Int, RemotePress>() } // Remote buttons with a double-press or hold action
    val keyScope = rememberCoroutineScope()
    var panelIndex by remember { mutableIntStateOf(0) }
    // In the channel list, moving through the groups shows that group's channels after a short pause.
    var browsing by remember { mutableStateOf<Category?>(null) }
    LaunchedEffect(browsing) {
        val c = browsing ?: return@LaunchedEffect
        delay(300)
        if (c != category) {
            vm.selectCategory(c, save = false)
            // Start on the playing channel if this group has it, else on the first row.
            panelIndex = current?.let { vm.positionOf(c, it) } ?: 0
        }
    }

    MatchRefreshRate(enabled = settings.matchRefreshRate, frameRate = playback.frameRate)
    LaunchedEffect(Unit) { graph.longBack.collect { vm.close() } }
    val inPip by graph.player.inPip.collectAsStateWithLifecycle()
    LaunchedEffect(inPip) { if (inPip) vm.close() }
    LifecycleStartEffect(Unit) {
        vm.ensurePlaying()
        onStopOrDispose { }
    }

    val inFullscreen = overlay == Overlay.None || overlay == Overlay.Banner
    var videoRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    DisposableEffect(inFullscreen) {
        graph.player.fullscreenVisible = inFullscreen
        onDispose { graph.player.fullscreenVisible = false }
    }
    var lastInputAt by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    // "Close the channel list and options after N s": an idle panel closes by itself.
    LaunchedEffect(overlay, settings.panelTimeoutSec, lastInputAt, playback.isPaused) {
        val seconds = settings.panelTimeoutSec
        if (seconds > 0 && (overlay is Overlay.Panel || overlay == Overlay.Options)) {
            delay(seconds * 1_000L)
            vm.close()
        }
    }
    LaunchedEffect(inFullscreen, playback.error) {
        if (inFullscreen && playback.error == null) focusSoon(rootFocus)
    }

    fun openPanel(categories: Boolean) {
        val ch = current
        if (ch == null) { vm.open(Overlay.Panel(categories)); return }
        graph.appScope.launch {
            panelIndex = vm.positionOf(category, ch)
            vm.open(Overlay.Panel(categories))
        }
    }

    // The TV guide, or the channel list when the viewer turned the guide off.
    // Opened from the video (Right, the Guide key, a card or button): Back in the guide comes back here (GitHub #63).
    fun showGuide() { app.tiviate.ui.guide.GuideLaunch.fromVideo = true; nav.push(Screen.Guide) }
    fun openGuide() { if (settings.guideScreen) showGuide() else openPanel(categories = false) }

    // The player options: the cards in the options row, and the actions remote buttons can be given (Settings → Remote buttons).
    // Reddit (AXO831): the channels watched before the previous one, as cards after it (shown and hidden with it).
    val earlier by androidx.compose.runtime.produceState(emptyList<app.tiviate.data.db.ChannelEntity>(), current?.id, overlay == Overlay.Options) {
        value = vm.earlierChannels(setOfNotNull(current?.id, graph.player.previous.value?.id))
    }

    val libraryCount by remember(playlist?.id) { graph.library.shownCount(playlist?.id) }.collectAsStateWithLifecycle(0)
    // A game on the playing channel: the options show "This game" with its other channels (looked up while they're open).
    val game by produceState<ThisGame?>(null, current?.stableKey, overlay == Overlay.Options) {
        if (overlay == Overlay.Options) value = current?.let { c -> runCatching { thisGame(graph, c) }.getOrNull() }
    }
    val hasRecordings by remember { graph.db.recordings().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val kidsOn by graph.profiles.kidsOn.collectAsStateWithLifecycle(false)

    // Report 478: Android 7 boxes (and builds without libmpv for the device) get no Player card that would do nothing.
    val secondPlayerSupported = remember { app.tiviate.player.MpvPlayer.supported(context) }
    fun optionItems(subtitle: String, watched: Watched): List<OptionItem> {
        fun pick(tag: String, kind: PickerKind) { vm.lastOptionTag = tag; vm.open(Overlay.Picker(kind)) }
        val ch = current
        val chKey = ch?.let { "${it.playlistId}:${it.stableKey}" }
        val onAir = catchup?.let { it.stopMs > System.currentTimeMillis() } == true // played from its start (discussion #184)
        return listOfNotNull(
            OptionItem("option_channels", t("Channels"), null) { vm.lastOptionTag = "option_channels"; openPanel(categories = false) },
            // With the guide turned off it stays here when the playlist has one: Right and Back keep their guide-less ways,
            // and Back from it returns to the channel (Reddit, Vincenz-G).
            if (settings.guideScreen || hasGuide) OptionItem("option_guide", t("TV guide"), null) { vm.close(); showGuide() } else null,
            // Discussion #15 (MagedShahen-0o0): with the guide turned off, Movies & Series was hard to reach on a TV.
            if (libraryCount > 0 && !kidsOn) OptionItem("option_library", t("Movies & Series"), null) { vm.close(); nav.push(Screen.Library) } else null,
            // Reddit (polfrey1, Realistic-Balance310): recordings were only in the guide's side menu, and people didn't find them.
            if (hasRecordings.isNotEmpty() && !kidsOn) OptionItem("option_recordings", t("Recordings"), null) { vm.close(); nav.push(Screen.Recordings) } else null,
            // Phones: a tap opens this menu straight away (GitHub #48), so leaving fullscreen is one of its first cards.
            if (phoneFullscreen) OptionItem("option_exit_fullscreen", t("Exit fullscreen"), null) { vm.close(); leaveFullscreen() } else null,
            // TVs: the same way out, also for touch screens in the TV layout that have no Back key (discussion #43).
            // On every layout: a car box with a small screen counts as a phone and has no Back key (discussion #43).
            OptionItem("option_exit", t("Exit Tiviate"), null) { (context as? Activity)?.finish() },
            // The channel's archive in one step (GitHub #16): the guide's "This channel" list, on what aired last.
            // Phones (GitHub #105, Denio-7: the card never showed though it was on): upright, the channel's own programme list.
            ch?.takeIf { settings.guideScreen && app.tiviate.core.catchup.Catchup.supported(app.tiviate.core.catchup.Catchup.effectiveType(it.catchupType, it.catchupSource, settings.catchupGuess), it.catchupSource) }?.let { c ->
                OptionItem("option_archive", t("Archive"), null) {
                    vm.close()
                    if (phoneFullscreen) { app.tiviate.ui.phone.PhoneHomeView.showProgrammes(c); leaveFullscreen() }
                    else { app.tiviate.ui.guide.GuideLaunch.archiveOf = c.stableKey; app.tiviate.ui.guide.GuideLaunch.fromVideo = true; nav.push(Screen.Guide) }
                }
            },
            // The rewind window holds the start of the programme being watched: jump there (PR #239). Otherwise, discussion #184
            // (drnks1-rgb), #105 (RWKomov): the programme on air from its start, through the channel's archive.
            watched.info?.now?.takeIf { catchup == null && startInWindow(engine.seekInfo(), it.startMs, System.currentTimeMillis()) != null }?.let { p ->
                OptionItem("option_start_over", t("From the start"), null) {
                    vm.lastOptionTag = "option_start_over"
                    startInWindow(engine.seekInfo(), p.startMs, System.currentTimeMillis())?.let {
                        vm.close()
                        engine.seekTo(it)
                        if (playback.isPaused) vm.togglePause()
                    }
                }
            } ?: ch?.takeIf { catchup == null && watched.atMs == null }?.let { c ->
                c.epgRef?.let(vm.nowNext::get)?.now?.takeIf {
                    app.tiviate.core.catchup.Catchup.fromStart(
                        app.tiviate.core.catchup.Catchup.effectiveType(c.catchupType, c.catchupSource, settings.catchupGuess), c.catchupSource, c.catchupDays,
                        it.startMs, it.stopMs, System.currentTimeMillis(),
                    )
                }?.let { p ->
                    OptionItem("option_start_over", t("From the start"), null) {
                        vm.lastOptionTag = "option_start_over"
                        graph.appScope.launch {
                            val pl = graph.playlists.get(c.playlistId)
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { if (graph.player.playCatchup(c, pl, p.title, p.startMs, p.stopMs)) vm.close() }
                        }
                    }
                }
            },
            OptionItem("option_playpause", if (playback.isPaused) t("Play") else t("Pause"), if (playback.isPaused) t("Paused") else if (catchup != null) t("Catch-up") else t("Live")) {
                vm.lastOptionTag = "option_playpause"
                vm.togglePause()
            },
            // Also after rewinding live TV and playing on (Sofiane: back to live from the timeline).
            if (playback.isPaused || catchup != null || behindLive(engine.seekInfo(), archive = false)) OptionItem("option_live", t("Back to live"), null) {
                vm.lastOptionTag = "option_playpause"
                // From an archived programme: the channel live again; after a pause: the live edge.
                if (catchup != null) ch?.let { graph.player.tune(it, playlist?.userAgent) } else engine.goLive()
            } else null,
            // GitHub #87: a stream that froze starts again from here, without zapping away and back.
            if (ch != null) OptionItem("option_reload", t("Reload"), null) { vm.lastOptionTag = "option_reload"; vm.close(); graph.player.retry() } else null,
            // The second player by hand (Settings → Playback): this channel plays with mpv from now on, or back with the usual one.
            if (ch != null && catchup == null && secondPlayerSupported) OptionItem("option_player", t("Player"), if (graph.player.engine.onSecondPlayer) "mpv" else t("Usual")) {
                vm.lastOptionTag = "option_player"
                vm.close()
                vm.showToast(when (graph.player.engine.switchPlayer()) {
                    true -> t("This channel now plays with mpv")
                    false -> t("This channel now plays with the usual player")
                    null -> t("The second player can't play this here")
                })
            } else null,
            OptionItem("option_audio", t("Audio"), playback.audioLabel ?: t("Default")) { pick("option_audio", PickerKind.AUDIO) },
            if (catchup != null) OptionItem("option_speed", t("Speed"), app.tiviate.ui.library.speedLabel(engine.speed)) { pick("option_speed", PickerKind.SPEED) } else null,
            graph.player.previous.value?.let { prev ->
                OptionItem("option_previous", t("Last channel"), prev.name) { vm.lastOptionTag = "option_previous"; vm.close(); vm.previousChannel() }
            },
            *earlier.mapIndexed { i, c ->
                OptionItem("option_recent_${i + 1}", t("Recent"), c.name) { vm.lastOptionTag = "option_recent_${i + 1}"; vm.close(); vm.playEarlier(c) }
            }.toTypedArray(),
            OptionItem("option_subtitles", t("Subtitles"), subtitle) { pick("option_subtitles", PickerKind.SUBTITLES) },
            OptionItem("option_subtitle_sync", t("Subtitle sync"), subtitleSyncDeltaLabel(settings.subtitleOffsetFor(chKey))) { pick("option_subtitle_sync", PickerKind.SUBTITLE_SYNC) },
            OptionItem("option_audio_sync", t("Audio sync"), audioSyncLabel(settings.audioOffsetMs)) { pick("option_audio_sync", PickerKind.AUDIO_SYNC) },
            OptionItem("option_pip", t("Picture-in-picture"), null) {
                vm.lastOptionTag = "option_pip"
                vm.close()
                if ((context as? app.tiviate.MainActivity)?.enterPip() != true) vm.showToast(t("This TV doesn't support picture-in-picture"))
            },
            OptionItem("option_display", t("Display"), settings.displayModeFor(chKey).label) { pick("option_display", PickerKind.DISPLAY) },
            OptionItem("option_zoom", t("Zoom"), "${settings.zoomPercent}%") { pick("option_zoom", PickerKind.ZOOM) },
            OptionItem(
                "option_quality", t("Quality"),
                if (playback.videoHeight > 0) "${playback.videoWidth} × ${playback.videoHeight}" else t("Automatic"),
            ) { pick("option_quality", PickerKind.QUALITY) },
            game?.takeIf { catchup == null }?.let { g -> OptionItem("option_this_game", t("This game"), g.title) { pick("option_this_game", PickerKind.THIS_GAME) } },
            if (catchup == null && (settings.repeatsAsSources || settings.qualityCopiesAsOne || playlists.count { it.enabled } > 1)) OptionItem("option_sources", t("Sources"), sourceCount.takeIf { it > 1 }?.let { tf("Link %d / %d", vm.currentLine(), it) } ?: tf("Link %d", vm.currentLine())) {
                pick("option_sources", PickerKind.SOURCES)
            } else null,
            OptionItem("option_stats", t("Stats"), if (showStats) t("On") else t("Off")) { vm.lastOptionTag = "option_stats"; vm.toggleStats() },
            OptionItem("option_sleep", t("Sleep timer"), sleepMinutes?.let { tf("%d min left", it) } ?: t("Off")) { pick("option_sleep", PickerKind.SLEEP) },
            OptionItem("option_screen_off", t("Screen off"), null) { vm.close(); screenOff = true },
            OptionItem("option_multiview", t("Multi-view"), null) { vm.lastOptionTag = "option_multiview"; vm.close(); nav.push(Screen.MultiView) },
            // While an archive plays, Record saves that programme from the archive (#105, Denio-7), not the channel live.
            // One still on air (from its start, discussion #184) records live as usual: its archive holds only what has aired.
            ch?.takeIf { settings.recordingAllowed && catchup != null && !onAir && recordingNow == null }?.let {
                OptionItem("option_record", t("Record"), null) {
                    vm.lastOptionTag = "option_record"
                    vm.showToast(if (graph.player.recordArchive()) t("Recording started") else t("Recording failed"))
                }
            },
            ch?.takeIf { settings.recordingAllowed && (catchup == null || onAir || recordingNow != null) }?.let { c ->
                OptionItem("option_record", if (recordingNow != null) t("Stop recording") else t("Record"), if (recordingNow != null) "REC" else null) {
                    vm.lastOptionTag = "option_record"
                    val running = recordingNow
                    if (running != null) {
                        graph.appScope.launch { app.tiviate.data.record.Recordings.stop(context, running.id) }
                        vm.showToast(t("Recording stopped"))
                    } else {
                        // The programme on air (to its end), or an hour when the guide doesn't say.
                        val now = System.currentTimeMillis()
                        val programme = c.epgRef?.let(vm.nowNext::get)?.now
                        val until = programme?.stopMs?.takeIf { it > now + 5 * 60_000 }?.plus(app.tiviate.data.record.Recordings.lateMs(settings)) ?: (now + 60 * 60_000)
                        graph.appScope.launch { app.tiviate.data.record.Recordings.schedule(context, served ?: c, programme?.title ?: c.name, now, until) }
                        vm.showToast(tf("Recording until %s", android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(until))))
                    }
                }
            },
            ch?.let {
                OptionItem("option_favorite", t("Favorite"), if (it.stableKey in favorites) t("Added") else t("Not added")) {
                    vm.lastOptionTag = "option_favorite"
                    vm.toggleFavorite(it)
                }
            },
            ch?.let {
                OptionItem("option_external", t("Other player"), null) {
                    if (!ExternalPlayer.open(context, (served ?: it).streamUrl, it.name)) vm.showToast(t("No other video player is installed"))
                }
            },
            ch?.let { OptionItem("option_channel", t("Channel options"), null) { vm.lastOptionTag = "option_channel"; vm.close(); sheet = SheetTarget(it.playlistId, it, category, vm.nowNext[it.epgRef]?.now?.title) } },
            OptionItem("option_search", t("Search"), null) { vm.close(); nav.push(Screen.Search) },
            OptionItem("option_settings", t("Settings"), null) { vm.close(); nav.push(Screen.Settings) },
            // Ask Tiviate as an option card, so a remote button can open it too (Settings → Remote control → Remote buttons).
            if (!kidsOn && settings.assistantShown) OptionItem("option_assistant", t("Ask Tiviate"), null) { vm.close(); nav.push(Screen.Assistant) } else null,
        )
    }

    val kidsProfile by graph.profiles.kidsOn.collectAsStateWithLifecycle(false)
    // Settings → Remote buttons: an action of the viewer's for a button.
    fun runAction(action: String) {
        when (action) {
            RemoteButtons.NOTHING -> Unit
            RemoteButtons.OPTIONS -> vm.open(Overlay.Options)
            RemoteButtons.INFO -> vm.showInfo()
            RemoteButtons.GROUPS -> openPanel(categories = true)
            RemoteButtons.EXIT -> (context as? Activity)?.finish()
            RemoteButtons.LIBRARY -> if (!kidsProfile) { vm.close(); nav.push(Screen.Library) } // a viewer's email: no key went there
            RemoteButtons.SPORTS -> if (!kidsProfile) { vm.close(); nav.push(Screen.Sports) }
            RemoteButtons.CHANNEL_UP -> vm.zap(forward = true)
            RemoteButtons.HIDE_CHANNEL -> if (!kidsProfile) vm.hideCurrent()
            // Refused while "Do not disturb" is on (SecurityException): the volume just stays.
            RemoteButtons.VOLUME_UP, RemoteButtons.VOLUME_DOWN -> runCatching {
                context.getSystemService(android.media.AudioManager::class.java)?.adjustStreamVolume(
                    android.media.AudioManager.STREAM_MUSIC,
                    if (action == RemoteButtons.VOLUME_UP) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER,
                    android.media.AudioManager.FLAG_SHOW_UI,
                )
            }
            RemoteButtons.CHANNEL_DOWN -> vm.zap(forward = false)
            RemoteButtons.NEXT_PLAYLIST, RemoteButtons.PREVIOUS_PLAYLIST -> {
                val enabled = vm.playlists.value.filter { it.enabled }
                RemoteButtons.stepPlaylist(enabled.map { it.id }, settings.activePlaylistId, forward = action == RemoteButtons.NEXT_PLAYLIST)
                    ?.let { id -> vm.switchPlaylist(id); enabled.firstOrNull { it.id == id }?.let { vm.showToast(it.name) } }
                    ?: vm.showToast(t("There is no other playlist"))
            }
            "option_guide" -> openGuide() // the channel list when the guide is turned off
            else -> RemoteButtons.favoritePlace(action)?.let { place ->
                // GitHub #172: the channel in that place of Favorites, in the order Favorites shows.
                keyScope.launch {
                    val pid = settings.activePlaylistId ?: return@launch
                    val channel = graph.channels.channelAt(pid, Category.Favorites, place)
                    // The lookup comes back on a database thread; the player is only ever touched on the main one.
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        if (channel != null) vm.tune(channel) else vm.showToast(tf("Favorites has no channel %d", place))
                    }
                }
            } ?: run {
                val ref = current?.epgRef
                val at = playedAtMs(engine.seekInfo(), System.currentTimeMillis())
                val onAir = ref?.let(vm.nowNext::get)
                fun invoke(watched: Watched) { optionItems(subtitle = "", watched).firstOrNull { it.tag == action }?.onClick?.invoke() }
                // Rewound live TV: "From the start" means the programme being watched, looked up first.
                if (action == "option_start_over" && at != null && ref != null && catchup == null) {
                    keyScope.launch {
                        val found = vm.programmesAt(ref, at)
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { invoke(Watched(found, at)) }
                    }
                } else invoke(Watched(onAir, null))
            }
        }
    }

    // Discussion #184: tiviate://live leads back to the picture from the channel list and the options too, not only from other screens.
    LaunchedEffect(Unit) { graph.openScreen.collect { if (it == Screen.Player) vm.close() } }

    var archiveSkipAt by remember { mutableLongStateOf(0L) }
    // A held Left/Right in the archive: a few steps a second whatever the remote's repeat rate, growing while held (GitHub #81).
    fun archiveSkip(native: AndroidKeyEvent, back: Boolean) {
        if (native.repeatCount > 0 && native.eventTime - archiveSkipAt < 250) return
        archiveSkipAt = native.eventTime
        val step = archiveStepSec(native.eventTime - native.downTime, settings.archiveSkipSec) * 1_000L
        engine.seekBy(if (back) -step else step)
        vm.showBanner()
    }

    fun defaultKey(native: AndroidKeyEvent): Boolean {
        val down = native.action == AndroidKeyEvent.ACTION_DOWN
        // The error card's buttons sit in a row: Left/Right move between them (Up/Down still zap).
        if (playback.issue != null && (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT || native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT)) return false
        when (native.keyCode) {
            AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                when (okPress.onKey(native)) {
                    // "OK opens the channel list" (Settings): the list on the playing channel, as TiviMate has it.
                    KeyAction.Short -> if (!vm.commitPeek()) {
                        when {
                            settings.okOpensChannelList -> openPanel(categories = false)
                            settings.okShowsInfo -> vm.showInfo() // hides by itself (a viewer's email)
                            else -> vm.open(Overlay.Options)
                        }
                    }
                    KeyAction.Long -> vm.open(Overlay.Options)
                    KeyAction.None -> Unit
                }
                return true
            }
            // "Swap channel up and down" (Settings) turns these the other way round.
            AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_PAGE_UP -> {
                if (down && native.repeatCount % 3 == 0) vm.zap(forward = !settings.invertChannelKeys)
                return true
            }
            // Down opens the options (owner's choice); with "Up/Down change channel" it zaps back instead.
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                if (settings.upDownMode == UpDownMode.ZAP) {
                    if (down && native.repeatCount % 3 == 0) vm.zap(forward = settings.invertChannelKeys)
                } else if (down && native.repeatCount == 0) {
                    vm.open(Overlay.Options)
                }
                return true
            }
            AndroidKeyEvent.KEYCODE_CHANNEL_DOWN, AndroidKeyEvent.KEYCODE_PAGE_DOWN -> {
                if (down && native.repeatCount % 3 == 0) vm.zap(forward = settings.invertChannelKeys)
                return true
            }
            // Info bar opened with Info: Left/Right look at the previous/next channel's programme; OK switches to it.
            AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                when {
                    settings.leftRightZap -> if (down && native.repeatCount % 3 == 0) vm.zap(forward = false)
                    !down -> Unit
                    // In the archive Left/Right skip back and ahead (GitHub #53); the channel list and guide are in the options.
                    catchup != null && engine.seekInfo() != null -> archiveSkip(native, back = true)
                    overlay == Overlay.Banner && vm.canPeek -> vm.peek(forward = false)
                    // The channel list first; Left again opens the categories.
                    else -> openPanel(categories = false)
                }
                return true
            }
            AndroidKeyEvent.KEYCODE_LAST_CHANNEL -> { if (down) vm.previousChannel(); return true }
            AndroidKeyEvent.KEYCODE_MEDIA_STOP -> { if (down) { graph.player.stop(); if (settings.guideScreen) nav.push(Screen.Guide) }; return true }
            AndroidKeyEvent.KEYCODE_DPAD_RIGHT, AndroidKeyEvent.KEYCODE_GUIDE, AndroidKeyEvent.KEYCODE_TV_INPUT -> {
                val right = native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                when {
                    right && settings.leftRightZap -> if (down && native.repeatCount % 3 == 0) vm.zap(forward = true)
                    !down -> Unit
                    right && catchup != null && engine.seekInfo() != null -> archiveSkip(native, back = false)
                    right && overlay == Overlay.Banner && vm.canPeek -> vm.peek(forward = true)
                    else -> openGuide()
                }
                return true
            }
            AndroidKeyEvent.KEYCODE_MENU, AndroidKeyEvent.KEYCODE_SETTINGS -> { if (down) vm.open(Overlay.Options); return true }
            AndroidKeyEvent.KEYCODE_INFO -> { if (down) vm.showInfo(); return true }
            AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AndroidKeyEvent.KEYCODE_MEDIA_PLAY, AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down) {
                    val paused = playback.isPaused
                    if (native.keyCode == AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                        (native.keyCode == AndroidKeyEvent.KEYCODE_MEDIA_PLAY && paused) ||
                        (native.keyCode == AndroidKeyEvent.KEYCODE_MEDIA_PAUSE && !paused)
                    ) vm.togglePause()
                }
                return true
            }
            AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD, AndroidKeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
            AndroidKeyEvent.KEYCODE_MEDIA_REWIND, AndroidKeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> {
                if (engine.seekInfo() == null) return false
                if (down) {
                    val forward = native.keyCode == AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD || native.keyCode == AndroidKeyEvent.KEYCODE_MEDIA_SKIP_FORWARD
                    val step = if (catchup != null) settings.archiveSkipSec * 1_000L else 10_000L
                    engine.seekBy(if (forward) step else -step)
                    vm.showBanner()
                }
                return true
            }
            AndroidKeyEvent.KEYCODE_SEARCH -> { if (down) nav.push(Screen.Search); return true }
            in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 -> {
                if (down) vm.digit(native.keyCode - AndroidKeyEvent.KEYCODE_0)
                return true
            }
            in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9 -> {
                if (down) vm.digit(native.keyCode - AndroidKeyEvent.KEYCODE_NUMPAD_0)
                return true
            }
        }
        return false
    }

    // A press of a button with no action of its own (but a double-press or hold one): what the button always does.
    fun defaultPress(code: Int) {
        val at = SystemClock.uptimeMillis()
        defaultKey(AndroidKeyEvent(at, at, AndroidKeyEvent.ACTION_DOWN, code, 0))
        defaultKey(AndroidKeyEvent(at, at, AndroidKeyEvent.ACTION_UP, code, 0))
    }

    fun handleKey(native: AndroidKeyEvent): Boolean {
        val down = native.action == AndroidKeyEvent.ACTION_DOWN
        val code = native.keyCode
        // A dialog is up (channel sheet, picker): nothing here may zap behind it. The zapping keys stop here; every other
        // key (arrows, OK) goes on to the dialog's rows, as the focus moves only after this handler lets a key go.
        if (sheet != null || overlay is Overlay.Picker) {
            return when (code) {
                AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_PAGE_UP,
                AndroidKeyEvent.KEYCODE_CHANNEL_DOWN, AndroidKeyEvent.KEYCODE_PAGE_DOWN,
                in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9,
                in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9,
                -> true
                else -> false
            }
        }
        // Settings → Remote buttons: a button given its own actions does those; the others work as always.
        // OK, the arrows and CH± only in advanced mode (Back never: holding it brings the normal keys back).
        if (RemoteButtons.KEYS.any { it.first == code } || (settings.remoteAdvanced && RemoteButtons.ADVANCED_KEYS.any { it.first == code })) {
            val single = settings.buttonActions[code]
            val double = settings.buttonDoubleActions[code]
            val long = settings.buttonLongActions[code]
            if (double != null || long != null) {
                val press = presses.getOrPut(code) { RemotePress() }
                fun single() { if (single != null) runAction(single) else defaultPress(code) }
                if (press.expire(native.eventTime) != null) single()
                when (press.onKey(down, native.repeatCount, native.eventTime, hasDouble = double != null, hasLong = long != null)) {
                    RemotePress.Kind.LONG -> runAction(long!!)
                    RemotePress.Kind.DOUBLE -> runAction(double!!)
                    RemotePress.Kind.SINGLE -> single()
                    null -> if (!down && press.waiting) keyScope.launch {
                        delay(RemoteButtons.DOUBLE_PRESS_MS)
                        if (press.expire(SystemClock.uptimeMillis()) != null) single()
                    }
                }
                return true
            }
            if (single != null) {
                val volume = single == RemoteButtons.VOLUME_UP || single == RemoteButtons.VOLUME_DOWN
                if (down && (native.repeatCount == 0 || volume)) runAction(single)
                return true
            }
        }
        return defaultKey(native)
    }

    // Back: close the top overlay, otherwise show the TV guide (the channel keeps playing in its preview).
    // Without the guide, Back leaves the app (after a second press, unless that is turned off).
    var lastBackAt by remember { mutableLongStateOf(0L) }
    BackHandler(enabled = LocalScreenActive.current) {
        when {
            sheet != null -> sheet = null
            overlay is Overlay.Picker -> vm.open(Overlay.Options)
            !inFullscreen -> vm.close()
            overlay == Overlay.Banner -> vm.close()
            phoneFullscreen -> leaveFullscreen()
            // Sports Mode: Sports is the home Back returns to.
            app.tiviate.ui.search.SportsMode.on -> nav.push(Screen.Sports)
            settings.guideScreen -> nav.push(Screen.Guide)
            !settings.confirmExit || SystemClock.uptimeMillis() - lastBackAt < 2_000 -> (context as? Activity)?.finish()
            else -> {
                lastBackAt = SystemClock.uptimeMillis()
                vm.showToast(t("Press Back again to exit"))
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .backgroundWithHole(Color.Black, { videoRect })
            .testTag("player_screen")
            .focusRequester(rootFocus)
            .onPreviewKeyEvent {
                lastInputAt = SystemClock.uptimeMillis()
                val native = it.nativeKeyEvent
                when {
                    screenOff -> { if (native.action == AndroidKeyEvent.ACTION_DOWN) { screenOff = false; wakeKey = native.keyCode }; true }
                    wakeKey == native.keyCode -> { if (native.action == AndroidKeyEvent.ACTION_UP) wakeKey = null; true }
                    // Discussion #184: a button set to a Favorites channel also plays it with the channel list or the options open.
                    !inFullscreen && RemoteButtons.KEYS.any { k -> k.first == native.keyCode } && RemoteButtons.favoritePlace(settings.buttonActions[native.keyCode]) != null -> {
                        if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0) { vm.close(); runAction(settings.buttonActions.getValue(native.keyCode)) }
                        true
                    }
                    else -> false
                }
            }
            .focusable()
            .onKeyEvent { if (inFullscreen) handleKey(it.nativeKeyEvent) else false }
            // Phones/tablets: tap shows touch controls, vertical swipe zaps. TVs never send these.
            // Any touch, also on a control, counts as use for the idle timers (seen first, never consumed).
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (e.changes.any { it.pressed }) lastInputAt = SystemClock.uptimeMillis() // a hovering mouse isn't use
                    }
                }
            }
            .pointerInput(Unit) {
                // A tap opens the options with the programme on now (GitHub #48); another tap on the video closes them.
                detectTapGestures(onTap = { if (overlay == Overlay.None || overlay == Overlay.Banner) vm.open(Overlay.Options) else vm.close() })
            }
            .sideSwipes(settings.touchSideGestures, onLevel = { sideLevel = it }) { forward ->
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate)
                vm.zap(forward = forward)
            },
    ) {
        val channelKey = current?.let { "${it.playlistId}:${it.stableKey}" }
        // Channel list in preview mode: the video moves into a window at the top right.
        val preview = settings.listPreview && overlay is Overlay.Panel
        val videoModifier = if (preview) {
            Modifier.align(Alignment.TopEnd).padding(Tokens.SafeMargin)
                .width(PreviewLayout.videoWidth(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp)).aspectRatio(16f / 9f)
        } else {
            Modifier.fillMaxSize()
        }
        VideoSlot(settings.displayModeFor(channelKey), settings.zoomPercent, videoModifier, blackOnSwitch = settings.blackOnSwitch, onBounds = { videoRect = it })
        if (showStats) StatsOverlay(engine)
        sideLevel?.let { (zone, level) -> SideLevelIndicator(zone, level, Modifier.align(if (zone < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 48.dp)) }

        // Switching: the previous channel's picture is still on screen (TextureView, or the still of it), so the spinner waits.
        val held by engine.heldPicture.collectAsStateWithLifecycle()
        // Once the wait is over the spinner shows by itself, also when nothing else on the screen changes.
        var waited by remember(held) { mutableStateOf(false) }
        LaunchedEffect(held) { if (held != null) { delay(1_500); waited = true } }
        val holdingLastFrame = (settings.videoTextureView || (held != null && !waited)) && !settings.blackOnSwitch &&
            playback.retrying == 0 && playback.notice == null && ChannelSwitch.holdingRecent()
        if (playback.isBuffering && !playback.isPaused && playback.error == null && !holdingLastFrame) BufferingIndicator(playback.retrying, playback.notice)
        if (playback.isPaused) PausedBadge()
        if (recordingNow != null && inFullscreen) {
            androidx.tv.material3.Text(
                "● REC", modifier = Modifier.align(Alignment.TopStart).padding(28.dp).testTag("rec_badge"),
                style = androidx.compose.ui.text.TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
            )
        }
        // Watching a catch-up: with no overlay up, a catch-up looks exactly like live. A badge in the
        // corner opposite the REC one says which one it is.
        if (catchup != null && inFullscreen && settings.catchupBadge) { // GitHub #105 (Denio-7): it can be turned off
            androidx.tv.material3.Text(
                // On a dark backing: grey text alone vanished on bright pictures (checked on screen).
                t("Catch-up"), modifier = Modifier.align(Alignment.TopEnd).padding(28.dp)
                    .background(Color.Black.copy(alpha = 0.6f), Tokens.SmallShape).padding(horizontal = 10.dp, vertical = 4.dp).testTag("catchup_badge"),
                style = androidx.compose.ui.text.TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
            )
        }

        val bannerChannel = pending ?: current
        // Groups that count from 1 (discussion #56): the banner and the options show the channel's place there too.
        val fromOne = app.tiviate.data.numbersFromOne(category, settings.numberEachGroup, settings.numberFavorites)
        val bannerPlace by androidx.compose.runtime.produceState<Int?>(null, bannerChannel?.id, category, fromOne) {
            value = bannerChannel?.takeIf { fromOne }?.let { vm.placeOf(category, it) }
        }
        // GitHub #150: on a channel that can be rewound, the seek bar is the one bar (no programme progress line too).
        val seekShown = rememberSeekShown(engine)
        when (val o = overlay) {
            Overlay.None -> Unit
            Overlay.Banner -> bannerChannel?.let {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally) {
                    val onAir = it.epgRef?.let(vm.nowNext::get)
                    val watched = if (pending == null && catchup == null) rememberWatched(engine, it.epgRef, onAir, vm::programmesAt) else Watched(onAir, null)
                    ZapBanner(
                        it, watched.info, playback, settings.showChannelNumbers, requestInfo = { ref -> vm.loadNowNext(listOf(ref)) },
                        source = playingFrom?.takeIf { pending == null }?.let { from ->
                            // A link of the same channel (multi-source) shows as a line; another playlist keeps its name.
                            if (from.playlist.id == current?.playlistId && sourceCount > 1) tf("Link %d", vm.currentLine())
                            else tf("Playing from %s", from.playlist.name)
                        }
                            ?: if (settings.showPlaylistAndGroup) listOfNotNull(playlist?.name, it.groupName).joinToString("  ·  ") else null,
                        above = { SeekBar(engine, interactive = false, span = catchup?.let { it.startMs to it.stopMs }, epgRef = it.epgRef?.takeIf { pending == null }) },
                        catchup = catchup,
                        number = bannerPlace,
                        seekable = seekShown,
                        playedAtMs = watched.atMs,
                    )
                }
            }
            is Overlay.Panel -> {
                val items = vm.channels.collectAsLazyPagingItems()
                ChannelPanel(
                    channels = items,
                    category = category,
                    current = current,
                    categoriesFocused = o.categoriesFocused,
                    railEntries = remember(groups, playlists, playlist?.id, customGroups, settings.showAllChannels, settings.showFavoritesGroup, settings.showRecentGroup, hasGuide, settings.sports.sportsScores, settings.showSports, settings.favoritesOnly, showCatchup, settings.playlistSections, settings.allPlaylistsChannels) {
                        railEntries(
                            groups, playlists, playlist?.id, customGroups,
                            settings.showAllChannels, settings.showFavoritesGroup, settings.showRecentGroup, sports = settings.showSports && (hasGuide || settings.sports.sportsScores), favoritesOnly = settings.favoritesOnly, showCatchup = showCatchup,
                            allPlaylistsChannels = settings.allPlaylistsChannels,
                        ).let { if (settings.playlistSections) railTree(it, playlists, playlist?.id) else it }
                    },
                    onRowMenu = { ch -> sheet = SheetTarget(ch.playlistId, ch, category) },
                    onGroupMenu = { c -> playlist?.id?.let { sheet = SheetTarget(it, null, c) } },
                    refocus = listRefocus,
                    wrap = settings.wrapLists,
                    favorites = favorites,
                    nowNext = vm.nowNext,
                    showNumbers = settings.showChannelNumbers,
                    numberFromOne = fromOne,
                    showProgramme = settings.listShowProgramme,
                    showDescription = settings.listShowDescription,
                    initialIndex = panelIndex,
                    requestNowNext = vm::loadNowNext,
                    onTune = { ch ->
                        when {
                            ch.isSame(current) -> vm.close()
                            settings.alwaysExternalPlayer -> { if (!ExternalPlayer.open(context, ch.streamUrl, ch.name, useRemembered = true)) vm.showToast(t("No other video player is installed")) }
                            else -> { vm.tune(ch); if (!settings.stayOnList) { vm.close(); vm.showBanner() } }
                        }
                    },
                    autoplayDelaySec = settings.autoplayDelaySec,
                    onAutoplay = { ch -> if (!ch.isSame(current)) vm.tune(ch) },
                    onRail = { entry ->
                        when (entry) {
                            RailEntry.Search -> { vm.close(); nav.push(Screen.Search) }
                            RailEntry.Sports -> { vm.close(); nav.push(Screen.Sports) }
                            RailEntry.Settings -> { vm.close(); nav.push(Screen.Settings) }
                            is RailEntry.SwitchPlaylist -> vm.switchPlaylist(entry.playlist.id, keepPlaying = true) {
                                browsing = null
                                panelIndex = 0
                                vm.open(Overlay.Panel(categoriesFocused = false))
                            }
                            is RailEntry.Header -> Unit // the list opens and closes its section itself
                            is RailEntry.Pick -> {
                                browsing = null
                                vm.selectCategory(entry.category)
                                val ch = current
                                if (ch == null) panelIndex = 0
                                graph.appScope.launch {
                                    if (ch != null) panelIndex = vm.positionOf(entry.category, ch)
                                    vm.open(Overlay.Panel(categoriesFocused = false))
                                }
                            }
                        }
                    },
                    onOpenRail = { vm.open(Overlay.Panel(categoriesFocused = true)) },
                    // GitHub #198: Left past the groups opens the guide's side menu (Movies & Series, Recordings…) in one step.
                    onMenu = if (formFactor == app.tiviate.ui.FormFactor.TV) ({ vm.close(); app.tiviate.ui.guide.GuideLaunch.openMenu = true; showGuide() }) else null,
                    onCloseRail = {
                        // Right straight after moving to a group: show that group (the debounce hadn't fired yet).
                        val c = browsing
                        browsing = null
                        if (c != null && c != category) {
                            vm.selectCategory(c)
                            val ch = current
                            graph.appScope.launch {
                                panelIndex = ch?.let { vm.positionOf(c, it) } ?: 0
                                vm.open(Overlay.Panel(categoriesFocused = false))
                            }
                        } else {
                            vm.rememberGroup()
                            vm.open(Overlay.Panel(categoriesFocused = false))
                        }
                    },
                    onBrowse = { browsing = it },
                    // Reports #154 #155: Left on a channel with an archive opens what it aired, as in TiviMate.
                    hasArchive = { c -> settings.leftToArchive && settings.guideScreen && app.tiviate.core.catchup.Catchup.supported(app.tiviate.core.catchup.Catchup.effectiveType(c.catchupType, c.catchupSource, settings.catchupGuess), c.catchupSource) },
                    onArchive = { c -> vm.close(); app.tiviate.ui.guide.GuideLaunch.archiveOf = c.stableKey; app.tiviate.ui.guide.GuideLaunch.fromVideo = true; nav.push(Screen.Guide) },
                    // Every box with this list, not just those that say they're a TV (#84: an Amlogic box counted as a tablet).
                    programmes = settings.programmesBesideList && app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.PHONE,
                    details = settings.detailsBesideList,
                    descriptionUnderVideo = settings.listPreview,
                    currentBadges = streamBadges(playback),
                    playable = { c, p ->
                        app.tiviate.core.catchup.Catchup.available(
                            app.tiviate.core.catchup.Catchup.effectiveType(c.catchupType, c.catchupSource, settings.catchupGuess), c.catchupSource, c.catchupDays,
                            p.startMs, p.stopMs, System.currentTimeMillis(),
                        )
                    },
                    // OK on a programme: an aired one plays from the archive, the one on now plays, a later one gets a reminder.
                    onProgramme = { c, p ->
                        val at = System.currentTimeMillis()
                        when {
                            p.stopMs <= at -> graph.appScope.launch {
                                val pl = graph.playlists.get(c.playlistId)
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { if (graph.player.playCatchup(c, pl, p.title, p.startMs, p.stopMs)) vm.close() }
                            }
                            p.startMs <= at -> { vm.tune(c); vm.close() }
                            else -> graph.appScope.launch {
                                val set = app.tiviate.data.Reminders.toggle(context, graph.settings, c, p.title, p.startMs)
                                vm.showToast(if (set) tf("Reminder set for %s", app.tiviate.ui.guide.dayLabel(p.startMs, at) + " " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(p.startMs))) else t("Reminder cancelled"))
                            }
                        }
                    },
                )
            }
            Overlay.Options -> {
                val ch = current
                val subtitle = remember(playback.channelKey, overlay, playback.tracksVersion) { engine.textTracks().firstOrNull { it.selected }?.label ?: t("Off") }
                val onAir = ch?.epgRef?.let(vm.nowNext::get)
                val watched = if (catchup == null) rememberWatched(engine, ch?.epgRef, onAir, vm::programmesAt) else Watched(onAir, null)
                OptionsPanel(
                    channel = ch,
                    info = watched.info,
                    playedAtMs = watched.atMs,
                    playback = playback,
                    showNumber = settings.showChannelNumbers,
                    requestInfo = { ref -> vm.loadNowNext(listOf(ref)) },
                    focusTag = vm.lastOptionTag,
                    savedScroll = vm.optionsScroll,
                    onLeave = { vm.optionsScroll = it },
                    onUse = { vm.lastOptionTag = it },
                    top = {
                        SeekBar(
                            engine, onUse = { lastInputAt = SystemClock.uptimeMillis() }, span = catchup?.let { it.startMs to it.stopMs },
                            onLive = { vm.close(); ch?.let { graph.player.tune(it, playlist?.userAgent) } },
                            epgRef = ch?.epgRef,
                        )
                    },
                    catchup = catchup,
                    number = bannerPlace.takeIf { ch?.id == bannerChannel?.id },
                    options = optionItems(subtitle, watched).filter { (if (it.tag.startsWith("option_recent_")) "option_previous" else it.tag) !in settings.hiddenOptionCards }
                        .sortedBy { optionOrder(settings.optionCards, it.tag) },
                    wrap = settings.wrapLists,
                    source = if (settings.showPlaylistAndGroup) listOfNotNull(playlist?.name, ch?.groupName).joinToString("  ·  ").ifEmpty { null } else null,
                    seekable = seekShown,
                )
            }
            is Overlay.Picker -> {
                PlayerPicker(o, vm) { vm.open(Overlay.Options) }
            }
        }

        playback.issue?.let { issue ->
            ErrorCard(
                issue = issue,
                detail = playback.issueDetail,
                channel = current,
                onRetry = { graph.player.retry() },
                onNext = { vm.zap(forward = true) },
                onExternal = { current?.let { if (!ExternalPlayer.open(context, it.streamUrl, it.name)) vm.showToast(t("No other video player is installed")) } },
            )
        }
        sheet?.let { t -> ChannelSheet(t, onClose = { sheet = null }, onMessage = vm::showToast) }
        // "Clock on the video": always visible in fullscreen at the chosen corner.
        if (inFullscreen && settings.clockCorner != app.tiviate.data.ClockCorner.OFF && !inPip) {
            val align = when (settings.clockCorner) {
                app.tiviate.data.ClockCorner.TOP_LEFT -> Alignment.TopStart
                app.tiviate.data.ClockCorner.TOP_RIGHT -> Alignment.TopEnd
                app.tiviate.data.ClockCorner.BOTTOM_LEFT -> Alignment.BottomStart
                else -> Alignment.BottomEnd
            }
            // Discussion #229 (Fareeworld): nearer the corner, and no box: white with a dark edge, as the subtitles.
            Box(Modifier.fillMaxSize().padding(Tokens.SafeMargin), contentAlignment = align) {
                app.tiviate.ui.components.Clock(
                    androidx.compose.ui.text.TextStyle(
                        color = Color.White, fontSize = Tokens.HeadingSize, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        shadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 6f),
                    ),
                )
            }
        }
        if (numberText.isNotEmpty()) NumberBadge(numberText)
        toast?.let { Toast(it) }
        if (screenOff) {
            var hint by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(3_000); hint = false }
            Box(
                Modifier.fillMaxSize().background(Color.Black).testTag("screen_off")
                    .pointerInput(Unit) { detectTapGestures { screenOff = false } },
                contentAlignment = Alignment.Center,
            ) {
                if (hint) androidx.tv.material3.Text(
                    t("Screen off. Press any button to bring the picture back."),
                    style = androidx.compose.ui.text.TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                )
            }
        }
    }
}

/** The brightness (zone -1) or volume (zone 1) level while swiping at the side of the video: an icon, a bar and the percent. */
@Composable
internal fun SideLevelIndicator(zone: Int, level: Float, modifier: Modifier) {
    val icon = when {
        zone < 0 -> androidx.compose.material.icons.Icons.Rounded.LightMode
        level <= 0f -> androidx.compose.material.icons.Icons.AutoMirrored.Rounded.VolumeOff
        else -> androidx.compose.material.icons.Icons.AutoMirrored.Rounded.VolumeUp
    }
    androidx.compose.foundation.layout.Column(
        modifier.background(Tokens.Scrim, Tokens.Shape).padding(horizontal = 14.dp, vertical = 16.dp).testTag("side_level"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        androidx.tv.material3.Icon(icon, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(26.dp))
        Box(Modifier.width(6.dp).height(140.dp).background(Tokens.Raised, Tokens.PillShape), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(level.coerceIn(0f, 1f)).background(Tokens.Cyan, Tokens.PillShape))
        }
        androidx.tv.material3.Text("${(level * 100).roundToInt()}%", style = androidx.compose.ui.text.TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize))
    }
}

/** Optional: switch the TV's refresh rate to match the video (e.g. 50 Hz for 25 fps) to remove judder. */
@Composable
internal fun MatchRefreshRate(enabled: Boolean, frameRate: Float?, resetDelayMs: Long = 0) {
    val activity = LocalContext.current as? Activity ?: return
    LaunchedEffect(enabled, frameRate) {
        if (!enabled || frameRate == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return@LaunchedEffect
        refreshReset.removeCallbacksAndMessages(null) // the last film's, still waiting: it would undo the rate picked here
        @Suppress("DEPRECATION")
        val display = activity.windowManager.defaultDisplay
        val modes = display.supportedModes.map { DisplayModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val cur = display.mode.let { DisplayModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val target = DisplayModeMatcher.pick(modes, cur, frameRate)
        // Discussion #121 (puxxi2003: "never switches between 50 and 60 Hz"): what was found, for the report.
        fun hz(f: Float) = String.format(java.util.Locale.ROOT, "%.2f", f)
        val rates = modes.filter { it.width == cur.width && it.height == cur.height }.map { hz(it.refreshRate) }.distinct().joinToString(", ")
        app.tiviate.data.EventLog.note("Player", "Refresh rate: video ${hz(frameRate)} fps, screen ${hz(cur.refreshRate)} Hz at ${cur.width}×${cur.height} (modes: $rates Hz) → ${target?.let { hz(it.refreshRate) + " Hz" } ?: "no match"}")
        target ?: return@LaunchedEffect
        if (target.id != cur.id) {
            val attrs = activity.window.attributes
            attrs.preferredDisplayModeId = target.id
            activity.window.attributes = attrs
        }
    }
    DisposableEffect(activity) {
        onDispose {
            if (activity.window.attributes.preferredDisplayModeId == 0) return@onDispose
            val reset = {
                val attrs = activity.window.attributes
                attrs.preferredDisplayModeId = 0
                activity.window.attributes = attrs
            }
            if (resetDelayMs > 0) refreshReset.postDelayed(reset, resetDelayMs) else reset()
        }
    }
}

private val refreshReset by lazy { android.os.Handler(android.os.Looper.getMainLooper()) } // lazy: unit tests load this file without a looper

/** Steps of 5 (report 668: 130 % too little, 140 % too much). */
internal val ZOOM_STEPS = (100..150 step 5).toList()
private val SLEEP_STEPS = listOf(15, 30, 60, 90, 120)
private val AUDIO_SYNC_STEPS = listOf(-500, -400, -300, -200, -150, -100, -50, 0, 50, 100, 150, 200, 300, 400, 500)

/** "0 ms", "Sound 100 ms later", "Sound 200 ms earlier". */
fun audioSyncLabel(ms: Int): String = when {
    ms == 0 -> "0 ms"
    ms > 0 -> tf("Sound %d ms later", ms)
    else -> tf("Sound %d ms earlier", -ms)
}

/** Compact numeric delta for the − / + readout: "0 ms", "+300 ms", "−1.5 s", "+1m 05.0s". */
fun subtitleSyncDeltaLabel(ms: Int): String {
    if (ms == 0) return "0 ms"
    val sign = if (ms > 0) "+" else "−"
    val absMs = kotlin.math.abs(ms.toLong())
    return when {
        absMs < 1_000L -> "$sign$absMs ms"
        absMs < 60_000L -> {
            val sec = java.text.NumberFormat.getInstance().apply {
                minimumFractionDigits = 1
                maximumFractionDigits = 1
            }.format(absMs / 1_000.0)
            "$sign$sec s"
        }
        else -> {
            val mins = absMs / 60_000L
            val remSec = (absMs % 60_000L) / 1_000.0
            val sec = java.text.NumberFormat.getInstance().apply {
                minimumIntegerDigits = 2
                minimumFractionDigits = 1
                maximumFractionDigits = 1
            }.format(remSec)
            "${sign}${mins}m ${sec}s"
        }
    }
}

/** "0 ms", "Subtitles 200 ms later", "Subtitles 1.5 s earlier". */
fun subtitleSyncLabel(ms: Int): String = when {
    ms == 0 -> "0 ms"
    ms >= 1_000 -> tf("Subtitles %s s later", formatSubtitleOffsetSeconds(ms.toLong()))
    ms > 0 -> tf("Subtitles %d ms later", ms)
    ms <= -1_000 -> tf("Subtitles %s s earlier", formatSubtitleOffsetSeconds(-ms.toLong()))
    else -> tf("Subtitles %d ms earlier", -ms)
}

private fun formatSubtitleOffsetSeconds(absMs: Long): String {
    if (absMs % 1_000L == 0L) return "${absMs / 1_000L}"
    return java.text.NumberFormat.getInstance().apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }.format(absMs / 1_000.0)
}

/**
 * Position of an option card: the viewer's order; "Back to live" sits right after Pause and a phone's "Exit fullscreen"
 * right after TV guide (GitHub #48); unknown cards go last.
 */
internal fun optionOrder(order: List<String>, tag: String): Double {
    val recent = tag.removePrefix("option_recent_").toIntOrNull() // the earlier channels follow "Previous channel"
    val after = if (recent != null) "option_previous" else mapOf("option_live" to "option_playpause", "option_exit_fullscreen" to "option_guide")[tag]
    val i = order.indexOf(after ?: tag)
    // A card newer than the viewer's saved order goes before its neighbour, not last.
    if (i < 0) app.tiviate.data.NEWER_CARDS[tag]?.let { order.indexOf(it) }?.takeIf { it >= 0 }?.let { return it - 0.5 }
    return if (i < 0) Double.MAX_VALUE else i + if (after != null) 0.5 + (recent ?: 0) / 10.0 else 0.0
}

/**
 * Vertical swipes on phones and tablets: with [sides] on (Settings → Playback, like mainstream video apps) the outer
 * quarters change brightness (left) / volume (right); the rest of the screen calls [onMiddle] (zapping) after a clear
 * swipe. Each move adds to where the swipe got to (smooth; reports #137 #139 #143) and [onLevel] shows Tiviate's own
 * indicator instead of Android's volume panel. Films and episodes have the same (sofiane, 11 Dec).
 */
@Composable
internal fun Modifier.sideSwipes(sides: Boolean, onLevel: (Pair<Int, Float>) -> Unit, onMiddle: ((forward: Boolean) -> Unit)? = null): Modifier {
    val context = LocalContext.current
    val level by rememberUpdatedState(onLevel)
    val middle by rememberUpdatedState(onMiddle)
    return pointerInput(sides) {
        val activity = context as? Activity
        val audio = activity?.getSystemService(android.media.AudioManager::class.java)
        val metrics = context.resources.displayMetrics
        var total = 0f
        var zone = 0 // 0 = the middle, -1 = brightness, 1 = volume
        var startBrightness = 0f
        var volumeAt = 0f
        var lastVolume = -1
        detectVerticalDragGestures(
            onDragStart = { pos ->
                total = 0f
                zone = when {
                    sides && pos.x < metrics.widthPixels / 4f -> -1
                    sides && pos.x > metrics.widthPixels * 3f / 4f -> 1
                    else -> 0
                }
                if (zone == -1 && activity != null) startBrightness = activity.window.attributes.screenBrightness.takeIf { it >= 0f } ?: 0.5f
                if (zone == 1 && audio != null) {
                    lastVolume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                    volumeAt = lastVolume.toFloat()
                }
            },
            onDragEnd = { if (zone == 0 && abs(total) > 120f) middle?.invoke(total < 0) },
        ) { _, dy ->
            when (zone) {
                -1 -> if (activity != null) {
                    startBrightness = (startBrightness - dy / metrics.heightPixels * 1.2f).coerceIn(0.02f, 1f)
                    activity.window.attributes = activity.window.attributes.apply { screenBrightness = startBrightness }
                    level(-1 to startBrightness)
                }
                1 -> if (audio != null) {
                    val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                    volumeAt = (volumeAt - dy / metrics.heightPixels * max * 1.5f).coerceIn(0f, max.toFloat())
                    val v = kotlin.math.round(volumeAt).toInt()
                    if (v != lastVolume) {
                        lastVolume = v
                        // Report #160: Android 17 on a Samsung refused this with a SecurityException.
                        runCatching { audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0) }
                    }
                    level(1 to volumeAt / max.coerceAtLeast(1))
                }
                else -> total += dy
            }
        }
    }
}

/**
 * The player's pickers (audio, subtitles, quality, display, zoom, sources, speed, sleep…). Also over the phone's upright
 * screen, as a sheet, without going fullscreen (GitHub #190, trmdi). [done]: the picker is closed or a choice made.
 */
@Composable
internal fun PlayerPicker(o: Overlay.Picker, vm: PlayerViewModel, done: () -> Unit) {
    val graph = LocalGraph.current
    val engine = graph.player.engine
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(graph.settings.latest)
    val playback by engine.state.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    val sleepMinutes by graph.player.sleepMinutes.collectAsStateWithLifecycle()
    fun save(change: (AppSettings) -> AppSettings) { graph.appScope.launch { graph.settings.update(change) } }
    when (o.kind) {
        PickerKind.AUDIO -> {
            val tracks = remember(o, playback.channelKey) { engine.audioTracks() }
            val forAll = settings.preferredAudioLanguage != null
            // Reports 421, 422: the Russian track was in the stream, but the usual HLS player shows only the first one and
            // the setting that finds the others was never found: offered right here.
            val channel = vm.current.collectAsStateWithLifecycle().value
            val hls = channel?.let { ".m3u8" in it.streamUrl.lowercase() || it.manifestType?.contains("hls", ignoreCase = true) == true } == true
            val lookForMore = if (hls && tracks.size <= 1 && !settings.hlsAllAudio) listOf(
                Choice(t("Look for more sound tracks"), false) {
                    save { it.copy(hlsAllAudio = true) }
                    vm.showToast(t("Looking for more sound tracks: Settings → Playback → Every sound track on HLS channels is now on."))
                    done()
                },
            ) else emptyList()
            ChoiceDialog(
                title = t("Audio"),
                choices = tracks.map { t ->
                    Choice(t.label, t.selected) {
                        engine.selectAudio(t)
                        if (forAll && t.language != null) save { it.copy(preferredAudioLanguage = t.language) }
                        done()
                    }
                } + lookForMore,
                toggle = ToggleChoice(t("Use this language for all channels"), forAll) { on ->
                    val lang = tracks.firstOrNull { it.selected }?.language
                    when {
                        !on -> save { it.copy(preferredAudioLanguage = null) }
                        lang != null -> save { it.copy(preferredAudioLanguage = lang) }
                        else -> vm.showToast(t("This track has no language set"))
                    }
                },
                empty = t("This channel has only one audio track."),
                tag = "track_dialog", onDismiss = { done() },
            )
        }
        PickerKind.SUBTITLES -> {
            val tracks = remember(o, playback.channelKey, playback.tracksVersion) { engine.textTracks() }
            ChoiceDialog(
                title = t("Subtitles"),
                // No tracks: say so, rather than a lone "Off" that can't be changed (Reddit, 5 Dec 2026).
                choices = if (tracks.isEmpty()) emptyList() else listOf(
                    Choice(t("Off"), tracks.none { it.selected }) {
                        engine.selectText(null)
                        if (settings.subtitlesForAll) save { it.copy(subtitlesForAll = false) }
                        done()
                    },
                ) + tracks.map { t ->
                    Choice(t.label, t.selected) {
                        engine.selectText(t)
                        if (settings.subtitlesForAll) save { it.copy(preferredTextLanguage = t.language) }
                        done()
                    }
                },
                toggle = ToggleChoice(t("Turn on for all channels"), settings.subtitlesForAll) { on ->
                    // No track chosen yet and no language saved: use the first track with a language (or the
                    // first undetermined track, which selectUndeterminedTextLanguage picks), so switching on
                    // actually selects a subtitle track instead of only enabling the track type.
                    val selected = tracks.firstOrNull { it.selected }
                    val lang = if (selected != null) selected.language
                        else settings.preferredTextLanguage
                            ?: tracks.firstOrNull { it.language != null }?.language
                    save { it.copy(subtitlesForAll = on, preferredTextLanguage = if (on) lang else it.preferredTextLanguage) }
                },
                empty = t("This channel sends no subtitles."),
                tag = "track_dialog", onDismiss = { done() },
            )
        }
        PickerKind.DISPLAY -> {
            val key = current?.let { "${it.playlistId}:${it.stableKey}" }
            var applyAll by remember(o) { mutableStateOf(key == null || key !in settings.channelDisplayModes) }
            val effective = settings.displayModeFor(key)
            ChoiceDialog(
                title = t("Display"),
                choices = DisplayMode.entries.map { m ->
                    Choice(m.label, m == effective) {
                        save { s ->
                            if (applyAll || key == null) s.copy(displayMode = m, channelDisplayModes = s.channelDisplayModes - (key ?: ""))
                            else s.copy(channelDisplayModes = s.channelDisplayModes + (key to m))
                        }
                        done()
                    }
                },
                toggle = key?.let {
                    ToggleChoice(t("Apply to all channels"), applyAll) { on ->
                        applyAll = on
                        if (on) save { s -> s.copy(channelDisplayModes = s.channelDisplayModes - it) }
                    }
                },
                tag = "display_dialog", onDismiss = { done() },
            )
        }
        PickerKind.ZOOM -> ChoiceDialog(
            title = t("Zoom (all channels)"),
            choices = ZOOM_STEPS.map { z -> Choice("$z%", z == settings.zoomPercent) { save { it.copy(zoomPercent = z) }; done() } },
            tag = "zoom_dialog", onDismiss = { done() },
        )
        PickerKind.QUALITY -> {
            val tracks = remember(o, playback.channelKey) { engine.videoTracks() }
            val auto = remember(o) { engine.isAutoQuality() }
            ChoiceDialog(
                title = t("Quality"),
                choices = listOf(Choice(t("Automatic"), auto) { engine.selectVideo(null); done() }) +
                    tracks.map { t -> Choice(t.label, !auto && t.selected) { engine.selectVideo(t); done() } },
                tag = "quality_dialog", onDismiss = { done() },
            )
        }
        PickerKind.AUDIO_SYNC -> ChoiceDialog(
            title = t("Audio sync (all channels)"),
            choices = AUDIO_SYNC_STEPS.map { ms -> Choice(audioSyncLabel(ms), ms == settings.audioOffsetMs) { save { it.copy(audioOffsetMs = ms) }; done() } },
            tag = "audio_sync_dialog", onDismiss = { done() },
        )
        PickerKind.SUBTITLE_SYNC -> {
            val key = current?.let { "${it.playlistId}:${it.stableKey}" }
            var applyAll by remember(o) { mutableStateOf(key == null || (key !in settings.channelSubtitleOffsets && settings.subtitleOffsetMs != 0)) }
            val effective = settings.subtitleOffsetFor(key)
            // Each step only moves the subtitles; the value is saved once, when the dialog closes (a write per 110 ms step
            // was slow on Fire TVs), and the player keeps the tried value until then.
            var pending by remember(o) { mutableStateOf<Int?>(null) }
            val all by rememberUpdatedState(applyAll)
            DisposableEffect(o) {
                onDispose {
                    val ms = pending
                    graph.appScope.launch {
                        if (ms != null) graph.settings.update { s ->
                            if (all || key == null) s.copy(subtitleOffsetMs = ms, channelSubtitleOffsets = s.channelSubtitleOffsets - (key ?: ""))
                            else s.copy(channelSubtitleOffsets = if (ms == s.subtitleOffsetMs) s.channelSubtitleOffsets - key else s.channelSubtitleOffsets + (key to ms))
                        }
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { graph.player.trySubtitleOffset(null) }
                    }
                }
            }
            SubtitleSyncDialog(
                offsetMs = effective,
                onOffsetChange = { ms -> pending = ms; graph.player.trySubtitleOffset(ms) },
                toggle = key?.let {
                    ToggleChoice(t("Apply to all channels"), applyAll) { on ->
                        applyAll = on
                        // On: the value shown now goes for every channel (this channel's own isn't thrown away).
                        if (on) {
                            val now = pending ?: effective
                            pending = null
                            save { s -> s.copy(subtitleOffsetMs = now, channelSubtitleOffsets = s.channelSubtitleOffsets - it) }
                        }
                    }
                },
                tag = "subtitle_sync_dialog",
                onDismiss = { done() },
            )
        }
        PickerKind.SOURCES -> {
            val ch = current
            val sources = produceState<List<PlaylistChannel>?>(null, o, playback.channelKey) {
                value = ch?.let { vm.sources(it) }
            }
            // Nothing until the links are looked up (closing here would shut the list before it opens).
            sources.value?.let { list ->
                ChoiceDialog(
                    title = t("Sources"),
                    // Discussion #167 (puxxi2003): "Link 1…4" alone said nothing; each source shows its name, playlist and the
                    // size it played at (once played this session), as "Other versions" does.
                    choices = list.mapIndexed { i, src ->
                        val height = vm.seenHeights[src.channel.stableKey] ?: vm.seenHeights["${src.channel.playlistId}:${src.channel.stableKey}"]
                        Choice(
                            src.channel.name.ifBlank { tf("Link %d", i + 1) },
                            // A bare key is the channel's own playlist playing: another playlist's same channel has the same key (Reddit).
                            (src.channel.playlistId == current?.playlistId && playback.channelKey == src.channel.stableKey) || playback.channelKey == "${src.channel.playlistId}:${src.channel.stableKey}",
                            detail = listOfNotNull(tf("Link %d", i + 1), src.playlist.name, height?.let(::resolutionLabel) ?: qualityLabel(src.channel.qualityRank)).joinToString("  ·  "),
                        ) { vm.playSource(src); done() }
                    },
                    empty = t("This channel has only one link."),
                    tag = "sources_dialog", onDismiss = { done() },
                )
            }
        }
        PickerKind.THIS_GAME -> {
            val ch = current
            val game = produceState<ThisGame?>(null, o) { value = ch?.let { runCatching { thisGame(graph, it) }.getOrNull() } ?: ThisGame("", emptyList()) }
            game.value?.let { g ->
                ChoiceDialog(
                    title = g.title.ifEmpty { t("This game") },
                    choices = g.channels.map { (c, why) -> Choice(c.name, c.stableKey == ch?.stableKey, detail = why) { if (c.stableKey != ch?.stableKey) vm.tune(c); done() } },
                    empty = t("No other channel shows this game."), tag = "this_game_dialog", onDismiss = { done() },
                )
            }
        }
        PickerKind.SPEED -> ChoiceDialog(
            title = t("Speed"),
            choices = app.tiviate.ui.library.SPEEDS.map { v -> Choice(app.tiviate.ui.library.speedLabel(v), v == engine.speed) { engine.setSpeed(v); done() } },
            tag = "speed_dialog", onDismiss = { done() },
        )
        PickerKind.SLEEP -> ChoiceDialog(
            title = t("Sleep timer"),
            choices = listOf(Choice(t("Off"), sleepMinutes == null) { graph.player.setSleepTimer(null); done() }) +
                SLEEP_STEPS.map { m -> Choice(tf("%d min", m), false) { graph.player.setSleepTimer(m); vm.showToast(tf("Tiviate will stop in %d min", m)); done() } },
            tag = "sleep_dialog", onDismiss = { done() },
        )
    }
}

/** The quality a source's name gives ([app.tiviate.core.match.QualityFamily.rank]), until it has played: names may be tidied of it (GitHub #202). */
private fun qualityLabel(rank: Int): String? = when (rank) {
    6 -> "8K"
    5 -> "4K"
    4 -> "FHD"
    3 -> "HD"
    1 -> "SD"
    else -> null
}

package app.tiviate.ui.library

import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import app.tiviate.ui.components.ScreenTitle
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.VodPlay
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.NetworkFolder
import app.tiviate.data.record.Recordings
import androidx.work.WorkInfo
import kotlinx.coroutines.flow.map
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.player.clock
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.launch

/** Recordings: the ones to come, the one running, and the finished ones to watch or delete. */
@Composable
fun RecordingsScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val recordings by remember { graph.db.recordings().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val first = remember { FocusRequester() }
    LaunchedEffect(recordings.isNotEmpty()) { focusSoon(first) }
    // GitHub #191: a delete can take a while on a USB drive; the row says so instead of looking stuck.
    var deleting by remember { mutableStateOf(emptySet<Long>()) }
    // GitHub #105: a copy to Download (a big file takes a while), and where it went or why not.
    var saving by remember { mutableStateOf(emptySet<Long>()) }
    var notice by remember { mutableStateOf<String?>(null) }
    // Android 9 and older: Download needs the storage permission, asked as Back up now asks it; OK again saves.
    val writePermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    // Settings → Recording → network folder: where each recording is, and its copy on the way there.
    val nasOn by remember { graph.settings.screenSettings.map { it.nas.nasEnabled } }.collectAsStateWithLifecycle(false)
    val copies by remember { androidx.work.WorkManager.getInstance(context).getWorkInfosByTagFlow(NetworkFolder.TAG) }.collectAsStateWithLifecycle(emptyList())
    val copyState = remember(copies) {
        copies.mapNotNull { w -> w.tags.firstNotNullOfOrNull { tag -> tag.takeIf { it.startsWith("nas-copy:") }?.removePrefix("nas-copy:")?.toLongOrNull() }?.let { it to w.state } }.toMap()
    }

    fun play(r: RecordingEntity) {
        val path = r.path ?: return
        nav.push(Screen.VodPlayer(VodPlay(r.playlistId, "recording:${r.id}", "${r.title} · ${r.channelName}", null, Recordings.playUrl(path))))
    }

    Column(Modifier.fillMaxSize().padding(start = Tokens.SafeMargin, top = Tokens.SafeMargin, end = Tokens.SafeMargin).testTag("recordings_screen"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ScreenTitle(Icons.Rounded.VideoLibrary, t("Recordings"))
        notice?.let { Text(it, modifier = Modifier.testTag("recordings_notice"), style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize)) }
        if (recordings.isEmpty()) {
            // New look: the empty state centred on a panel, with a recording mark, instead of a line at the top.
            Column(
                Modifier.fillMaxWidth().padding(top = 24.dp).background(Tokens.Surface, androidx.compose.foundation.shape.RoundedCornerShape(24.dp))
                    .border(1.dp, Tokens.TileEdge, androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).padding(32.dp).testTag("recordings_empty"),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(Modifier.size(72.dp).background(Tokens.Cyan.copy(alpha = 0.14f), androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
                    androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.FiberManualRecord, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(34.dp))
                }
                Text(
                    t("Nothing recorded yet. In the TV guide, long-press OK on a programme and pick Record; while watching, open the options and pick Record."),
                    modifier = Modifier.widthIn(max = 720.dp),
                    style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                )
                ActionButton(t("Back"), { nav.back() }, Modifier.focusRequester(first))
            }
        }
        androidx.compose.foundation.layout.BoxWithConstraints {
            val wide = maxWidth > 760.dp
            // The margin under the list is inside it: a card scrolls out at the screen's edge, not cut flat above it.
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(top = 8.dp, bottom = Tokens.SafeMargin)) {
                itemsIndexed(recordings, key = { _, r -> r.id }) { i, r ->
                    val where = whereLabel(r, copyState[r.id], nasOn)
                    RecordingCard(r, where, wide, Modifier.testTag("recording_$i")) {
                        val firstModifier = if (i == 0) Modifier.focusRequester(first) else Modifier
                        when (r.status) {
                            RecordingStatus.DONE -> ActionButton(t("Play"), { play(r) }, firstModifier, primary = true, tag = "recording_play_$i", icon = Icons.Rounded.PlayArrow)
                            RecordingStatus.RECORDING -> ActionButton(if (r.url != null) t("Stop download") else t("Stop recording"), { graph.appScope.launch { Recordings.stop(context, r.id) } }, firstModifier, tag = "recording_stop_$i", icon = Icons.Rounded.Stop)
                            RecordingStatus.SCHEDULED -> ActionButton(t("Cancel"), { graph.appScope.launch { Recordings.stop(context, r.id) } }, firstModifier, tag = "recording_cancel_$i", icon = Icons.Rounded.Close)
                        }
                        if (Recordings.savable(r)) {
                            val busy = r.id in saving
                            ActionButton(if (busy) t("Saving…") else t("Save to Downloads"), {
                                if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q &&
                                    androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED
                                ) {
                                    writePermission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                } else if (!busy) {
                                    saving = saving + r.id
                                    graph.appScope.launch {
                                        notice = try { tf("Saved in %s", Recordings.saveToDownloads(context, r)) } catch (e: Exception) { tf("Couldn't save: %s", e.message ?: e.javaClass.simpleName) }
                                        saving = saving - r.id
                                    }
                                }
                            }, tag = "recording_save_$i", icon = Icons.Rounded.Download, iconOnly = wide && !busy)
                        }
                        if (copyState[r.id] == WorkInfo.State.FAILED && !NetworkFolder.isRemote(r.path)) {
                            ActionButton(t("Copy again"), { graph.appScope.launch { NetworkFolder.queueIfOn(context, r.id) } }, tag = "recording_copy_$i", icon = Icons.Rounded.Refresh)
                        }
                        if (r.status != RecordingStatus.RECORDING) {
                            val busy = r.id in deleting
                            val beside = r.status == RecordingStatus.DONE || r.status == RecordingStatus.SCHEDULED
                            ActionButton(if (busy) t("Deleting…") else t("Delete"), {
                                if (!busy) {
                                    deleting = deleting + r.id
                                    graph.appScope.launch { try { Recordings.delete(context, r.id) } finally { deleting = deleting - r.id } }
                                }
                            }, if (beside) Modifier else firstModifier, tag = "recording_delete_$i", danger = true, icon = Icons.Rounded.Delete, iconOnly = wide && beside && !busy)
                        }
                    }
                }
            }
        }
    }
}

/**
 * One recording as a card: its channel's logo, title, when and how long, its state as a badge, and its [buttons]: at the
 * right on a TV ([wide]), under the text on a phone. The card lights up while one of its buttons has the focus.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun RecordingCard(r: RecordingEntity, where: String?, wide: Boolean, modifier: Modifier, buttons: @Composable () -> Unit) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val channel by androidx.compose.runtime.produceState<app.tiviate.data.db.ChannelEntity?>(null, r.id) { if (r.url == null) value = graph.db.channels().byKey(r.playlistId, r.stableKey) }
    var active by remember { mutableStateOf(false) }
    val touch = androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Touch
    val lit = active && !touch
    val shape = RoundedCornerShape(18.dp)
    val texts: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            app.tiviate.ui.components.ScrollText(r.title, scroll = lit, style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Bold))
            Text(r.channelName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val at = java.util.Date(r.startMs)
                Fact(Icons.Rounded.CalendarToday, android.text.format.DateFormat.getMediumDateFormat(context).format(at) + ", " + android.text.format.DateFormat.getTimeFormat(context).format(at))
                if (r.url == null) Fact(Icons.Rounded.Schedule, clock(r.stopMs - r.startMs))
                if (r.bytes > 0) Fact(Icons.Rounded.SdStorage, android.text.format.Formatter.formatShortFileSize(context, r.bytes))
            }
        }
    }
    val state: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            StatusBadge(r)
            listOfNotNull(r.error?.takeIf { r.status == RecordingStatus.FAILED }, where).forEach {
                Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
        }
    }
    val logo: @Composable () -> Unit = {
        Box(
            Modifier.size(width = if (wide) 104.dp else 60.dp, height = 60.dp).background(Tokens.Cyan.copy(alpha = 0.10f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            val c = channel
            if (c != null) app.tiviate.ui.components.ChannelLogo(c, 40.dp)
            else androidx.tv.material3.Icon(if (r.url != null) Icons.Rounded.Movie else Icons.Rounded.Tv, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(28.dp))
        }
    }
    val frame = modifier.fillMaxWidth().onFocusChanged { active = it.hasFocus }
        .background(if (lit) Tokens.Selected else Tokens.Surface, shape).border(if (lit) 2.dp else 1.dp, if (lit) Tokens.Cyan else Tokens.TileEdge, shape).padding(12.dp)
    if (wide) Row(frame, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        logo()
        texts(Modifier.weight(1f))
        state(Modifier.width(190.dp))
        Row(Modifier.widthIn(min = 200.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) { buttons() }
    } else Column(frame, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { logo(); texts(Modifier.weight(1f)) }
        state(Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { buttons() }
    }
}

/** A small icon and what it tells: the date, the length, the size. */
@Composable
private fun Fact(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        androidx.tv.material3.Icon(icon, contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.size(14.dp))
        Text(text, maxLines = 1, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
    }
}

/** The recording's state in a coloured pill: red while it records or when it failed, green when done, cyan when planned. */
@Composable
private fun StatusBadge(r: RecordingEntity) {
    val color = when (r.status) {
        RecordingStatus.RECORDING, RecordingStatus.FAILED -> Tokens.Danger
        RecordingStatus.DONE -> Tokens.Live
        RecordingStatus.SCHEDULED -> Tokens.Cyan
        else -> Tokens.TextSecondary
    }
    Text(
        statusLabel(r), maxLines = 1,
        modifier = Modifier.background(color.copy(alpha = 0.14f), Tokens.PillShape).border(1.dp, color.copy(alpha = 0.55f), Tokens.PillShape).padding(horizontal = 11.dp, vertical = 4.dp),
        style = AppTextStyle(color = color, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold),
    )
}

/** Where a finished recording is: on the network folder, on its way there, or on this device (said only once the network folder was used). */
@Composable
private fun whereLabel(r: RecordingEntity, copy: WorkInfo.State?, nasOn: Boolean): String? = when {
    NetworkFolder.isRemote(r.path) -> t("On the network folder")
    r.status != RecordingStatus.DONE -> null
    copy == WorkInfo.State.RUNNING -> t("Copying to the network folder…")
    copy == WorkInfo.State.ENQUEUED || copy == WorkInfo.State.BLOCKED -> t("On this device until it's copied to the network folder (on Wi-Fi or Ethernet)")
    copy == WorkInfo.State.FAILED -> t("On this device: it couldn't be copied to the network folder")
    nasOn -> t("On this device")
    else -> null
}

@Composable
private fun statusLabel(r: RecordingEntity): String = when (r.status) {
    RecordingStatus.SCHEDULED -> t("Scheduled")
    RecordingStatus.RECORDING -> if (r.url != null) t("● Downloading") else t("● Recording")
    RecordingStatus.DONE -> if (r.url != null) t("Downloaded") else t("Recorded")
    RecordingStatus.CANCELLED -> t("Cancelled")
    else -> t("Failed") // the reason stands under the badge
}

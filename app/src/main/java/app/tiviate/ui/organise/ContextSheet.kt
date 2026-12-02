package app.tiviate.ui.organise

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.tv.material3.Text
import app.tiviate.data.AppSettings
import app.tiviate.data.Category
import app.tiviate.data.ChannelSort
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.player.categoryLabel
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.launch
import app.tiviate.ui.t
import app.tiviate.ui.tf

/** What the long-OK menu is about: a channel (and its programme) seen inside [category]. */
data class SheetTarget(
    val playlistId: Long,
    val channel: ChannelEntity?,
    val category: Category,
    val programmeTitle: String? = null,
    /** When the programme starts (for "Remind me" on programmes still to come). */
    val programmeStartMs: Long? = null,
    /** When it ends (for "Record"). */
    val programmeStopMs: Long? = null,
)

private sealed interface SheetDialog {
    data object RenameChannel : SheetDialog
    data object AssignGuide : SheetDialog
    data object AddToGroup : SheetDialog
    data object RenameGroup : SheetDialog
    data object CreateGroup : SheetDialog
    /** The PIN first, then [then] (removing a lock needs the PIN). */
    data class Pin(val then: () -> Unit) : SheetDialog
}

/**
 * The long-OK menu (also Menu in the guide): what you can do with this programme, this channel
 * and the group you are in — favourites, hiding, renaming, guide link, own groups and managers.
 */
@Composable
fun ChannelSheet(
    target: SheetTarget, onClose: () -> Unit, onDescription: (() -> Unit)? = null, onMessage: (String) -> Unit = {},
    /** The channel's programmes as a list (phones). */
    onProgrammes: (() -> Unit)? = null,
) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsState(initial = AppSettings())
    val favorites by graph.channels.favoriteKeys(target.playlistId).collectAsState(initial = emptySet())
    var dialog by remember { mutableStateOf<SheetDialog?>(null) }
    val first = remember { FocusRequester() }
    // The TV menu takes the focus itself: the remote then moves here, never on the channel list behind it.
    val menuFocus = remember { FocusRequester() }
    val bottomSheet = app.tiviate.ui.components.usesBottomSheets()
    LaunchedEffect(dialog) {
        if (dialog != null) return@LaunchedEffect
        kotlinx.coroutines.delay(90)
        focusSoon(if (bottomSheet) first else menuFocus)
    }
    val ch = target.channel
    val cat = target.category
    // Back: from a dialog to the menu, from the menu to the screen.
    androidx.activity.compose.BackHandler { if (dialog != null) dialog = null else onClose() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val activeRecordings by remember { graph.db.recordings().observeActive() }.collectAsState(initial = emptyList())
    // How long this channel has been watched (Recent's watch time), shown by its name.
    val watchedSec by androidx.compose.runtime.produceState<Int?>(null, ch) { value = ch?.let { graph.db.history().entry(it.playlistId, it.stableKey)?.totalWatchSec } }

    // Parental control: locking needs a PIN to exist; unlocking needs the PIN (unless it was just entered).
    fun lockRow(tag: String, key: String, locked: Boolean, lockLabel: String, unlockLabel: String, lockedMessage: String, set: (AppSettings, Boolean) -> AppSettings): SheetItem.Row =
        SheetItem.Row(tag, if (locked) unlockLabel else lockLabel) {
            val change = { scope.launch { graph.settings.update { set(it, !locked) }; onMessage(if (locked) t("Unlocked") else lockedMessage); onClose() } }
            when {
                settings.pinHash == null -> { onMessage(t("Set a PIN first: Settings → Parental control")); onClose() }
                locked && !graph.player.unlocked.value -> dialog = SheetDialog.Pin { change() }
                else -> change()
            }
        }

    when (val d = dialog) {
        is SheetDialog.Pin -> {
            app.tiviate.ui.components.PinDialog(t("Enter the PIN"), onPin = { pin ->
                app.tiviate.data.Parental.matches(settings, pin).also { if (it) { graph.player.unlock(); d.then() } }
            }, onCancel = { dialog = null })
            return
        }
        SheetDialog.RenameChannel -> if (ch != null) {
            TextInputDialog(t("Rename channel"), t("Channel name"), ch.name, onSave = { name ->
                scope.launch { graph.channels.renameChannel(ch, name); onMessage(t("Channel renamed")); onClose() }
            }, onCancel = { dialog = null }, tag = "rename_channel_dialog")
            return
        }
        SheetDialog.AssignGuide -> if (ch != null) {
            AssignGuideDialog(ch, onDismiss = { dialog = null }) { onMessage(t("Guide updated")); onClose() }
            return
        }
        SheetDialog.AddToGroup -> if (ch != null) {
            AddToGroupDialog(target.playlistId, listOf(ch.stableKey), onDismiss = { dialog = null }) { name -> name?.let { onMessage(tf("Added to %s", it)) }; onClose() }
            return
        }
        SheetDialog.RenameGroup -> {
            val current = when (cat) { is Category.Group -> cat.name; is Category.Custom -> cat.name; else -> "" }
            TextInputDialog(t("Rename group"), t("Group name"), current, onSave = { name ->
                scope.launch {
                    when (cat) {
                        is Category.Group -> graph.channels.renameGroup(target.playlistId, cat.name, name)
                        is Category.Custom -> graph.channels.renameCustomGroup(cat.id, name)
                        else -> Unit
                    }
                    onClose()
                }
            }, onCancel = { dialog = null }, tag = "rename_group_dialog")
            return
        }
        SheetDialog.CreateGroup -> {
            TextInputDialog(t("New group"), t("Group name"), "", onSave = { name ->
                scope.launch {
                    graph.channels.createCustomGroup(target.playlistId, name)?.let { id ->
                        ch?.let { graph.channels.addToCustomGroup(id, listOf(it.stableKey)) }
                    }
                    onMessage(t("Group created"))
                    onClose()
                }
            }, onCancel = { dialog = null }, tag = "new_group_dialog")
            return
        }
        null -> Unit
    }

    val rows = buildList<SheetItem> {
        // Phones have Search and Settings in the bottom bar: the sheet starts with the channel.
        if (!bottomSheet) {
            add(SheetItem.Row("sheet_search", t("Search")) { onClose(); nav.push(Screen.Search) })
            add(SheetItem.Row("sheet_settings", t("Settings")) { onClose(); nav.push(Screen.Settings) })
        }
        if (target.programmeTitle != null && onDescription != null) {
            add(SheetItem.Header(target.programmeTitle))
            add(SheetItem.Row("sheet_description", t("Programme description")) { onClose(); onDescription() })
            val start = target.programmeStartMs
            val stop = target.programmeStopMs
            // Record the programme (on air now, or later).
            if (settings.recordingAllowed && ch != null && start != null && stop != null && stop > System.currentTimeMillis()) {
                val booked = activeRecordings.firstOrNull { it.playlistId == ch.playlistId && it.stableKey == ch.stableKey && it.stopMs >= stop && it.startMs <= maxOf(start, it.startMs) && it.title == target.programmeTitle }
                add(SheetItem.Row("sheet_record", if (booked != null) t("Cancel recording") else t("Record")) {
                    scope.launch {
                        if (booked != null) {
                            app.tiviate.data.record.Recordings.stop(context, booked.id)
                            onMessage(t("Recording cancelled"))
                        } else {
                            val from = maxOf(start, System.currentTimeMillis())
                            app.tiviate.data.record.Recordings.schedule(context, ch, target.programmeTitle, from, stop + app.tiviate.data.record.Recordings.LATE_MS)
                            onMessage(if (start > System.currentTimeMillis()) t("Recording scheduled") else t("Recording started"))
                        }
                        onClose()
                    }
                })
            }
            if (ch != null && start != null && start > System.currentTimeMillis()) {
                val reminded = app.tiviate.data.Reminders.key(ch.playlistId, ch.stableKey, start) in app.tiviate.data.Reminders.keys(settings)
                add(SheetItem.Row("sheet_remind", if (reminded) t("Cancel reminder") else t("Remind me")) {
                    scope.launch {
                        val set = app.tiviate.data.Reminders.toggle(context, graph.settings, ch, target.programmeTitle, start)
                        onMessage(if (set) tf("Reminder set for %s", android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(start))) else t("Reminder cancelled"))
                        onClose()
                    }
                })
            }
        }
        if (ch != null) {
            add(SheetItem.Header(ch.name + (watchedSec?.takeIf { it >= 60 }?.let { "  ·  " + tf("watched %s", watchTimeLabel(it)) } ?: "")))
            if (onProgrammes != null) add(SheetItem.Row("sheet_programmes", t("Programmes")) { onClose(); onProgrammes() })
            val fav = ch.stableKey in favorites
            add(SheetItem.Row("sheet_favorite", if (fav) t("Remove from Favorites") else t("Add to Favorites")) {
                scope.launch { val added = graph.channels.toggleFavorite(target.playlistId, ch.stableKey); onMessage(if (added) t("Added to Favorites") else t("Removed from Favorites")); onClose() }
            })
            add(SheetItem.Row("sheet_hide", t("Hide channel")) {
                scope.launch { graph.channels.setHidden(target.playlistId, listOf(ch.stableKey), true); onMessage(t("Hidden — show it again in Manage visibility")); onClose() }
            })
            val channelKey = app.tiviate.data.Parental.channelKey(ch)
            add(lockRow("sheet_lock", channelKey, channelKey in settings.lockedChannels, t("Lock channel"), t("Unlock channel"), t("Channel locked")) { s, lock ->
                s.copy(lockedChannels = if (lock) s.lockedChannels + channelKey else s.lockedChannels - channelKey)
            })
            add(SheetItem.Row("sheet_rename", t("Rename channel")) { dialog = SheetDialog.RenameChannel })
            if (ch.renamed) add(SheetItem.Row("sheet_restore_name", t("Restore channel name")) { scope.launch { graph.channels.restoreChannelName(ch); onClose() } })
            add(SheetItem.Row("sheet_assign_guide", t("Assign guide")) { dialog = SheetDialog.AssignGuide })
            add(SheetItem.Row("sheet_add_to_group", t("Add to group")) { dialog = SheetDialog.AddToGroup })
            if (cat is Category.Custom) {
                add(SheetItem.Row("sheet_remove_from_group", tf("Remove from %s", cat.name)) {
                    scope.launch { graph.channels.removeFromCustomGroup(cat.id, listOf(ch.stableKey)); onClose() }
                })
            }
            if (cat == Category.Recent) {
                add(SheetItem.Row("sheet_remove_recent", t("Remove from Recent")) {
                    scope.launch { graph.db.history().remove(target.playlistId, ch.stableKey); onMessage(t("Removed from Recent")); onClose() }
                })
            }
        }
        add(SheetItem.Header(categoryLabel(cat)))
        if (cat == Category.Favorites) add(SheetItem.Row("sheet_manage_favorites", t("Manage Favorites")) { onClose(); nav.push(Screen.ManageChannels(target.playlistId, cat, reorder = true)) })
        add(SheetItem.Row("sheet_visibility", t("Manage visibility")) { onClose(); nav.push(Screen.ManageChannels(target.playlistId, cat, reorder = false)) })
        if (cat != Category.Recent && cat != Category.Favorites) {
            add(SheetItem.Row("sheet_reorder", t("Reorder channels")) { onClose(); nav.push(Screen.ManageChannels(target.playlistId, cat, reorder = true)) })
        }
        if (cat == Category.All || cat is Category.Group) {
            add(SheetItem.Row("sheet_sort", tf("Sort channels: %s", settings.channelSort.label)) {
                scope.launch { graph.settings.update { it.copy(channelSort = ChannelSort.entries[(it.channelSort.ordinal + 1) % ChannelSort.entries.size]) } }
            })
        }
        if (cat is Category.Group || cat is Category.Custom) add(SheetItem.Row("sheet_rename_group", t("Rename group")) { dialog = SheetDialog.RenameGroup })
        if (cat is Category.Group) {
            val groupKey = app.tiviate.data.Parental.groupKey(target.playlistId, cat.name)
            add(lockRow("sheet_lock_group", groupKey, groupKey in settings.lockedGroups, t("Lock group"), t("Unlock group"), t("Group locked")) { s, lock ->
                s.copy(lockedGroups = if (lock) s.lockedGroups + groupKey else s.lockedGroups - groupKey)
            })
            add(SheetItem.Row("sheet_hide_group", t("Hide group")) {
                scope.launch { graph.channels.setGroupHidden(target.playlistId, cat.name, true); onMessage(t("Group hidden — show it again in Manage groups")); onClose() }
            })
        }
        if (cat is Category.Custom) {
            add(SheetItem.Row("sheet_delete_group", t("Delete group")) { scope.launch { graph.channels.deleteCustomGroup(cat.id); onMessage(t("Group deleted")); onClose() } })
        }
        add(SheetItem.Row("sheet_create_group", t("Create group")) { dialog = SheetDialog.CreateGroup })
        add(SheetItem.Row("sheet_manage_groups", t("Manage groups")) { onClose(); nav.push(Screen.ManageGroups(target.playlistId)) })
    }

    // The menu's own place: the first row (the channel's favourite toggle), then every arrow key moves it.
    val firstRow = remember(rows.size) {
        rows.indexOfFirst { it is SheetItem.Row && (ch == null || it.tag == "sheet_favorite") }.coerceAtLeast(0)
    }
    val listState = rememberLazyListState()
    val chosenState = remember(rows.size) { androidx.compose.runtime.mutableIntStateOf(firstRow) }
    val chosen by chosenState
    fun moveChoice(step: Int) {
        var i = chosenState.intValue + step
        while (i in rows.indices && rows[i] !is SheetItem.Row) i += step
        if (i in rows.indices) chosenState.intValue = i
    }
    LaunchedEffect(chosen) {
        if (rows.isEmpty()) return@LaunchedEffect
        // Only when the row is off screen, so the menu doesn't jump on every press.
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == chosen }) listState.animateScrollToItem(chosen.coerceIn(0, rows.lastIndex))
    }

    val list: @Composable (Modifier) -> Unit = { listModifier ->
        LazyColumn(listModifier, state = listState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(rows.size) { i ->
                when (val item = rows[i]) {
                    is SheetItem.Header -> Text(
                        item.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp),
                        style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                    )
                    is SheetItem.Row -> FocusSurface(
                        onClick = item.onClick,
                        modifier = (if (bottomSheet && i == firstRow) Modifier.focusRequester(first) else Modifier).fillMaxWidth().testTag(item.tag),
                        container = if (!bottomSheet && i == chosen) Tokens.Raised else Color.Transparent,
                        scale = 1.02f,
                    ) {
                        Text(item.label, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                    }
                }
            }
        }
    }
    if (bottomSheet) {
        app.tiviate.ui.components.BottomSheet(onClose, "channel_sheet") { list(Modifier.fillMaxWidth().weight(1f, fill = false)) }
    } else {
        Box(
            Modifier
                .fillMaxSize()
                .background(Tokens.ScrimSoft)
                .testTag("channel_sheet")
                .focusRequester(menuFocus)
                .focusable()
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.DirectionUp -> { moveChoice(-1); true }
                        Key.DirectionDown -> { moveChoice(1); true }
                        Key.DirectionLeft -> { onClose(); true }
                        Key.DirectionCenter, Key.Enter -> {
                            (rows.getOrNull(chosenState.intValue) as? SheetItem.Row)?.onClick()
                            true
                        }
                        else -> false
                    }
                },
            contentAlignment = Alignment.CenterEnd,
        ) {
            list(Modifier.width(520.dp).fillMaxHeight().background(Tokens.Surface).padding(horizontal = 16.dp, vertical = 24.dp))
        }

    }
}

private sealed interface SheetItem {
    data class Header(val title: String) : SheetItem
    data class Row(val tag: String, val label: String, val onClick: () -> Unit) : SheetItem
}

/** "45 min", "3 h 12 min": a channel's total watch time. */
internal fun watchTimeLabel(seconds: Int): String {
    val minutes = seconds / 60
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h" + if (minutes % 60 != 0) " ${minutes % 60} min" else ""
}

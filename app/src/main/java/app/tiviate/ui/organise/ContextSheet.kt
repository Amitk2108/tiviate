package app.tiviate.ui.organise

import androidx.compose.foundation.background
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
    data object ChannelNumber : SheetDialog
    data object GuideTime : SheetDialog
    data object AssignGuide : SheetDialog
    data object AddToGroup : SheetDialog
    data object RenameGroup : SheetDialog
    data object CreateGroup : SheetDialog
    /** Record series: every airing, or skipping episodes already recorded. */
    data object SeriesRecord : SheetDialog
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
    LaunchedEffect(dialog) { if (dialog == null) focusSoon(first) }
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
        SheetDialog.ChannelNumber -> if (ch != null) {
            TextInputDialog(t("Change number"), t("Number"), ch.number.toString(), onSave = { text ->
                val n = text.trim().toIntOrNull()?.takeIf { it in 1..99_999 }
                scope.launch {
                    if (n == null) onMessage(t("Type a number from 1 to 99999"))
                    else graph.channels.setNumber(ch, n).let { other ->
                        onMessage(if (other == null) tf("%s is now number %d", ch.name, n) else tf("%s is now number %d; %s has its old number", ch.name, n, other))
                    }
                    onClose()
                }
            }, onCancel = { dialog = null }, tag = "channel_number_dialog")
            return
        }
        SheetDialog.SeriesRecord -> if (ch != null && target.programmeTitle != null) {
            fun add(skip: Boolean) {
                val rule = app.tiviate.data.record.SeriesRecordings.Rule(ch.playlistId, ch.stableKey, target.programmeTitle, skip)
                scope.launch {
                    graph.settings.update { it.copy(seriesRecordings = it.seriesRecordings + rule.stored) }
                    app.tiviate.data.record.SeriesRecordings.bookDue(context)
                    onMessage(tf("Recording every \"%s\" on %s", target.programmeTitle, ch.name))
                    onClose()
                }
            }
            app.tiviate.ui.player.ChoiceDialog(
                t("Record series"),
                listOf(
                    app.tiviate.ui.player.Choice(t("Every airing"), false) { add(false) },
                    app.tiviate.ui.player.Choice(t("Skip repeats"), false) { add(true) },
                ),
                message = t("Records the show each time the guide lists it on this channel. Skip repeats leaves out episodes recorded before."),
                tag = "series_record_dialog", onDismiss = { dialog = null },
            )
            return
        }
        SheetDialog.GuideTime -> if (ch?.epgRef != null) {
            val ref = ch.epgRef!!
            val now = app.tiviate.data.GuideOffsets.decode(settings.guideOffsets)[ref] ?: 0
            app.tiviate.ui.player.ChoiceDialog(
                tf("Guide time for %s", ch.name),
                app.tiviate.data.GuideOffsets.STEPS.map { m ->
                    app.tiviate.ui.player.Choice(if (m == 0) t("As the guide says") else (if (m > 0) "+" else "−") + tf("%d min", kotlin.math.abs(m)), m == now) {
                        scope.launch {
                            graph.channels.shiftGuide(ref, now, m)
                            graph.settings.update { it.copy(guideOffsets = app.tiviate.data.GuideOffsets.with(it.guideOffsets, ref, m)) }
                            onMessage(t("Guide time changed"))
                            onClose()
                        }
                    }
                },
                tag = "guide_time_dialog", onDismiss = { dialog = null },
            )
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

    val bottomSheet = app.tiviate.ui.components.usesBottomSheets()
    // A kids profile: nothing that changes the list for everyone (Settings asks for the PIN).
    val kids by graph.profiles.kidsOn.collectAsState(initial = false)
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
                            app.tiviate.data.record.Recordings.schedule(context, ch, target.programmeTitle, from, stop + app.tiviate.data.record.Recordings.lateMs(settings))
                            onMessage(if (start > System.currentTimeMillis()) t("Recording scheduled") else t("Recording started"))
                        }
                        onClose()
                    }
                })
            }
            // Record series: this show on this channel, each time the guide lists it.
            if (settings.recordingAllowed && ch != null) {
                val series = settings.seriesRecordings.mapNotNull(app.tiviate.data.record.SeriesRecordings.Rule::parse)
                    .filter { it.playlistId == ch.playlistId && it.stableKey == ch.stableKey && it.title.equals(target.programmeTitle, ignoreCase = true) }
                if (series.isEmpty()) add(SheetItem.Row("sheet_record_series", t("Record series")) { dialog = SheetDialog.SeriesRecord })
                else add(SheetItem.Row("sheet_record_series", t("Stop recording the series")) {
                    scope.launch {
                        graph.settings.update { s -> s.copy(seriesRecordings = s.seriesRecordings - series.map { it.stored }.toSet()) }
                        onMessage(t("Series recording stopped. Recordings already booked stay in Recordings."))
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
            add(SheetItem.Row("sheet_number", tf("Change number (%d)", ch.number)) { dialog = SheetDialog.ChannelNumber })
            if (ch.renamed) add(SheetItem.Row("sheet_restore_name", t("Restore channel name")) { scope.launch { graph.channels.restoreChannelName(ch); onClose() } })
            add(SheetItem.Row("sheet_assign_guide", t("Assign guide")) { dialog = SheetDialog.AssignGuide })
            if (ch.epgRef != null) add(SheetItem.Row("sheet_guide_time", t("Guide time")) { dialog = SheetDialog.GuideTime })
            add(SheetItem.Row("sheet_add_to_group", t("Add to group")) { dialog = SheetDialog.AddToGroup })
            if (cat is Category.Custom) {
                add(SheetItem.Row("sheet_remove_from_group", tf("Remove from %s", cat.name)) {
                    scope.launch { graph.channels.removeFromCustomGroup(cat.id, listOf(ch.stableKey)); onClose() }
                })
            }
            if (cat == Category.Recent || cat == Category.AllRecent) {
                add(SheetItem.Row("sheet_remove_recent", t("Remove from Recent")) {
                    scope.launch { graph.db.history().remove(target.playlistId, ch.stableKey); onMessage(t("Removed from Recent")); onClose() }
                })
            }
        }
        add(SheetItem.Header(categoryLabel(cat)))
        // Global favorites too (an email: "a MOVE option in ALL FAVORITES"): they follow each playlist's own order, so
        // this opens the favourites of the channel's playlist to move them.
        if (cat == Category.Favorites || cat == Category.AllFavorites) add(SheetItem.Row("sheet_manage_favorites", t("Manage Favorites")) { onClose(); nav.push(Screen.ManageChannels(target.playlistId, Category.Favorites, reorder = true)) })
        // Favourites and Recent from all playlists only gather channels: each is managed in its own playlist.
        if (cat != Category.AllFavorites && cat != Category.AllRecent) add(SheetItem.Row("sheet_visibility", t("Manage visibility")) { onClose(); nav.push(Screen.ManageChannels(target.playlistId, cat, reorder = false)) })
        // Juan Carlos (email): Global favorites in his own order, mixing playlists.
        if (cat == Category.AllFavorites) add(SheetItem.Row("sheet_reorder", t("Reorder channels")) { onClose(); nav.push(Screen.ManageChannels(target.playlistId, cat, reorder = true)) })
        if (cat != Category.Recent && cat != Category.Favorites && cat != Category.AllFavorites && cat != Category.AllRecent) {
            add(SheetItem.Row("sheet_reorder", t("Reorder channels")) { onClose(); nav.push(Screen.ManageChannels(target.playlistId, cat, reorder = true)) })
        }
        if (cat == Category.All || cat is Category.Group) {
            add(SheetItem.Row("sheet_sort", tf("Sort channels: %s", settings.channelSort.label)) {
                scope.launch { graph.settings.update { it.copy(channelSort = ChannelSort.entries[(it.channelSort.ordinal + 1) % ChannelSort.entries.size]) } }
            })
        }
        if (cat is Category.Group || cat is Category.Custom) add(SheetItem.Row("sheet_rename_group", t("Rename group")) { dialog = SheetDialog.RenameGroup })
        // Reddit: "any way to clear the recent channels?" Also in Settings → Recent channels, but this is where people look.
        if (cat == Category.Recent) add(SheetItem.Row("sheet_clear_recent", t("Clear history")) {
            scope.launch { graph.playlists.clearHistory(target.playlistId); onMessage(t("History cleared")); onClose() }
        })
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
    }.filter { !kids || it !is SheetItem.Row || it.tag in KIDS_ROWS }

    val list: @Composable (Modifier) -> Unit = { listModifier ->
        LazyColumn(listModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val firstRow = rows.indexOfFirst { it is SheetItem.Row && (ch == null || it.tag == "sheet_favorite") }.coerceAtLeast(0)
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
                        modifier = (if (i == firstRow) Modifier.focusRequester(first) else Modifier).fillMaxWidth().testTag(item.tag),
                        container = Color.Transparent,
                        scale = 1.02f,
                    ) {
                        Text(item.label, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                    }
                }
            }
        }
    }
    if (app.tiviate.ui.components.usesBottomSheets()) {
        app.tiviate.ui.components.BottomSheet(onClose, "channel_sheet") { list(Modifier.fillMaxWidth().weight(1f, fill = false)) }
    } else {
        Box(Modifier.fillMaxSize().background(Tokens.ScrimSoft).testTag("channel_sheet"), contentAlignment = Alignment.CenterEnd) {
            list(Modifier.width(520.dp).fillMaxHeight().background(Tokens.Surface).padding(horizontal = 16.dp, vertical = 24.dp))
        }
    }
}

/** The rows a kids profile keeps. */
private val KIDS_ROWS = setOf("sheet_search", "sheet_settings", "sheet_description", "sheet_remind", "sheet_programmes", "sheet_favorite", "sheet_remove_recent")

private sealed interface SheetItem {
    data class Header(val title: String) : SheetItem
    data class Row(val tag: String, val label: String, val onClick: () -> Unit) : SheetItem
}

/** "45 min", "3 h 12 min": a channel's total watch time. */
internal fun watchTimeLabel(seconds: Int): String {
    val minutes = seconds / 60
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h" + if (minutes % 60 != 0) " ${minutes % 60} min" else ""
}

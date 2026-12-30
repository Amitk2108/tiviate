package app.tiviate.ui.settings

import app.tiviate.ui.theme.backdrop
import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.tiviate.data.withPhoneKeys
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.backup.DriveAuth
import app.tiviate.data.backup.DriveCode
import app.tiviate.data.backup.LanStore
import app.tiviate.data.backup.SyncDirection
import app.tiviate.data.backup.SyncProblem
import app.tiviate.data.backup.SyncResult
import app.tiviate.data.backup.SyncStore
import app.tiviate.data.backup.needsLogin
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.RowText
import app.tiviate.ui.components.ToggleRow
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val MODES = listOf("off", "cloud", "wifi", "drive", "webdav", "folder")

private fun modeLabel(mode: String) = when (mode) {
    "cloud" -> t("Sync code (encrypted)")
    "wifi" -> t("Same Wi-Fi")
    "drive" -> t("Your Google Drive")
    "webdav" -> t("WebDAV (Nextcloud, a NAS)")
    "folder" -> t("A folder (Syncthing, Dropbox, USB…)")
    else -> t("Off")
}

/** What went wrong, when the last sync failed (GitHub #92): the code, the network, or the error itself. */
private fun problemLabel(p: Pair<SyncProblem, String>) = when (p.first) {
    SyncProblem.WRONG_CODE -> t("Sync failed: wrong code. Type the code the other device shows.")
    SyncProblem.UNREACHABLE -> t("Sync failed: the other device didn't answer. Open Settings → Sync on it, on the same Wi-Fi.")
    SyncProblem.OTHER -> tf("Sync failed: %s", p.second)
    SyncProblem.NO_SETUP -> t("Sync failed: no setup has this sync code. Check the code.")
    SyncProblem.CODE_CHANGED -> t("This sync code was changed or deleted on another device. Enter the new code to sync again.")
    SyncProblem.REMOVED -> t("This device was removed from sync on another device. Enter the code again to sync.")
}

private fun resultLabel(r: String?) = when (r) {
    SyncResult.IN_SYNC.name -> t("In sync")
    SyncResult.SENT.name -> t("This device's setup was sent")
    SyncResult.RECEIVED.name -> t("The other setup was taken")
    SyncResult.MERGED.name -> t("Changes from both devices were kept")
    SyncResult.CHOOSE.name -> t("Both devices have a setup: choose which to keep")
    SyncResult.FAILED.name -> t("Sync failed: check the connection and the login")
    else -> null
}

/**
 * Settings → Sync: one setup on all the viewer's devices, without a server of ours: the same Wi-Fi, the viewer's
 * own Google Drive, WebDAV or a folder another app keeps in step.
 */
@Composable
internal fun SyncSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val running by graph.deviceSync.running.collectAsStateWithLifecycle()
    val problem by graph.deviceSync.lastProblem.collectAsStateWithLifecycle()
    // A sync that asked which setup to keep: the store to answer for (Wi-Fi: the device picked).
    var choosing by remember { mutableStateOf<SyncStore?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    suspend fun show(result: SyncResult, store: SyncStore?) {
        choosing = if (result == SyncResult.CHOOSE) store ?: graph.deviceSync.store(graph.settings.settings.first()) else null
        message = graph.deviceSync.lastProblem.value?.takeIf { result == SyncResult.FAILED }?.let(::problemLabel) ?: resultLabel(result.name)
    }
    fun run(store: SyncStore?, direction: SyncDirection = SyncDirection.AUTO) {
        scope.launch { show(graph.deviceSync.syncNow(direction, store), store) }
    }
    SectionColumn {
        Heading(t("Sync between devices"))
        Caption(t("Keeps your playlists, favourites, groups, watch progress and settings the same on your devices, without an account with us. When both devices changed since the last sync, the one you sync from wins."))
        ValueRow(t("Way to sync"), modeLabel(settings.syncMode), "setting_sync_mode") {
            graph.appScope.launch {
                graph.settings.update { it.copy(syncMode = MODES[(MODES.indexOf(it.syncMode) + 1) % MODES.size]) }
            }
            choosing = null
            message = null
        }
        when (settings.syncMode) {
            "cloud" -> CloudSync(onJoined = { show(it, null) })
            "wifi" -> WifiSync(onSync = { run(it) })
            "drive" -> DriveSync()
            "webdav" -> WebDavSync()
            "folder" -> FolderSync()
        }
        if (settings.syncMode in setOf("cloud", "drive", "webdav", "folder") && graph.deviceSync.store(settings) != null) {
            ToggleRow(t("Sync by itself"), settings.syncAuto, { graph.appScope.launch { graph.settings.update { it.copy(syncAuto = !it.syncAuto) } } }, tag = "setting_sync_auto", caption = t("When the app opens, when you leave it, and soon after you change something."))
            NavRow(if (running) t("Syncing…") else t("Sync now"), { if (!running) run(null) }, tag = "setting_sync_now")
        }
        val choice = choosing
        if (choice != null) {
            Caption(t("This device and the other one were both set up before their first sync. Which setup should both keep?"))
            NavRow(t("Keep this device's setup"), { run(choice, SyncDirection.SEND) }, tag = "setting_sync_send")
            NavRow(t("Use the other setup"), { run(choice, SyncDirection.TAKE) }, tag = "setting_sync_take")
        }
        val last = problem?.takeIf { settings.syncLastResult == SyncResult.FAILED.name }?.let(::problemLabel) ?: resultLabel(settings.syncLastResult)
        (message ?: last?.takeIf { settings.syncLastAt > 0 }?.let {
            it + " · " + android.text.format.DateUtils.getRelativeTimeSpanString(settings.syncLastAt)
        })?.let { Text(it, modifier = Modifier.testTag("setting_sync_status"), style = AppTextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold)) }
    }
}

/**
 * A sync code: start one or join one; with one, show it, choose whether playlist logins go too, see the devices (and
 * remove one), change the code when it got out, stop, or delete the setup from the server.
 */
@Composable
private fun CloudSync(onJoined: suspend (SyncResult) -> Unit) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val devices by graph.deviceSync.cloudDevices.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<app.tiviate.data.backup.CloudDevice?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) } // "change" or "delete"
    var link by remember { mutableStateOf<String?>(null) }
    // A link code lasts 10 minutes on the relay: it goes from the screen then too.
    link?.let { l -> LaunchedEffect(l) { delay(app.tiviate.data.backup.LinkCode.LIFETIME_MS); if (link == l) link = null } }
    val unreachable = t("Couldn't reach the sync server. Check the connection and try again.")
    // Long work goes on in the app's scope (leaving the screen doesn't cut a sync short); only its answer comes back here.
    // While a step runs it says so: a press meanwhile isn't silently lost (it's ignored until the step is done).
    fun work(job: suspend () -> String?) {
        if (busy) return
        busy = true
        note = t("Syncing…")
        graph.appScope.launch { val n = runCatching { job() }.getOrElse { unreachable }; scope.launch { note = n; busy = false } }
    }
    Caption(t("Your setup is locked with your sync code on this device before it leaves, and only your devices can open it: the server keeps the locked copy, can't read it and doesn't know whose it is. No account. Keep the code private: anyone with it gets your setup."))
    val code = settings.syncCloudCode
    if (code == null) {
        ActionButton(if (busy) t("Starting…") else t("Start syncing with a new code"), {
            work { graph.deviceSync.startCloud(); shown = true; null }
        }, primary = true, tag = "sync_cloud_start")
        Caption(t("Already syncing on another device? On it, choose Settings → Sync → \"Link a device with a one-time code\" and enter that code here (its sync code works too):"))
        CloudJoin(onJoined)
    } else {
        val current = link
        if (current == null) {
            NavRow(t("Link a device with a one-time code"), {
                work { link = graph.deviceSync.offerCloudLink(); null }
            }, tag = "sync_cloud_link", caption = t("A short code for the new device that works once, within 10 minutes. Your sync code isn't shown."))
        } else {
            InfoRow(t("One-time code"), caption = t("Enter it on the new device: Settings → Sync → Sync code, or \"Restore with a sync code\" on its first screen. It works once, within 10 minutes.")) {
                Text(
                    app.tiviate.data.backup.LinkCode.pretty(current), modifier = Modifier.testTag("sync_cloud_link_code"),
                    style = AppTextStyle(color = Tokens.Cyan, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp),
                )
            }
            NavRow(t("Cancel the one-time code"), { link = null; graph.appScope.launch { graph.deviceSync.cancelCloudLink(current) } }, tag = "sync_cloud_link_cancel")
        }
        InfoRow(t("Your sync code"), caption = t("Enter it on your other devices: Settings → Sync → Sync code, or \"Restore with a sync code\" on a new one.")) {
            Text(
                if (shown) app.tiviate.data.backup.SyncCode.pretty(code) else "••••-••••-••••-" + code.takeLast(4),
                modifier = Modifier.testTag("sync_cloud_code"),
                style = AppTextStyle(color = Tokens.Cyan, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp),
            )
        }
        NavRow(if (shown) t("Hide the code") else t("Show the code"), { shown = !shown }, tag = "sync_cloud_show")
        ToggleRow(
            t("Sync playlist logins"), settings.cloudSyncLogins,
            { graph.appScope.launch { graph.settings.update { it.copy(cloudSyncLogins = !it.cloudSyncLogins) }; graph.deviceSync.syncNow() } },
            tag = "sync_cloud_logins",
            caption = t("Usernames, passwords and playlist links go to your other devices too, locked like the rest. Off: everything else still syncs (favourites, channel names and numbers, settings); enter each playlist's login once on each device."),
        )
        if (devices.isNotEmpty()) Caption(tf("Devices with this code: %d", devices.size))
        devices.forEachIndexed { i, d ->
            val mine = d.id == settings.syncCloudDevice
            NavRow(
                d.name, { if (!mine) removing = d }, tag = "sync_cloud_device_$i",
                caption = if (mine) t("This device") else tf("Last seen %s", android.text.format.DateUtils.getRelativeTimeSpanString(d.seenAt).toString()),
            )
        }
        removing?.let { d ->
            Caption(tf("Remove %s? It stops syncing. To keep it out for good, change the code too.", d.name))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(t("Remove"), { removing = null; work { if (graph.deviceSync.removeCloudDevice(d.id)) null else unreachable } }, danger = true, tag = "sync_cloud_remove")
                ActionButton(t("Cancel"), { removing = null }, tag = "sync_cloud_remove_cancel")
            }
        }
        NavRow(t("Change the sync code"), { confirm = "change" }, tag = "sync_cloud_change", caption = t("When the code got out: the old one stops working, and your other devices need the new one."))
        NavRow(t("Stop syncing on this device"), { work { graph.deviceSync.leaveCloud(); null } }, tag = "sync_cloud_leave")
        NavRow(t("Delete from the server"), { confirm = "delete" }, tag = "sync_cloud_delete", danger = true, caption = t("For all your devices: the locked copy is deleted and the code stops working. Each device keeps its setup."))
        confirm?.let { what ->
            Caption(if (what == "change") t("Change the code? Your other devices stop syncing until you enter the new code on them.") else t("Delete your synced setup from the server? Your devices stop syncing."))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(if (what == "change") t("Change the code") else t("Delete"), {
                    confirm = null
                    work {
                        if (what == "change") graph.deviceSync.changeCloudCode()?.let { shown = true; t("New code made. Enter it on your other devices.") } ?: unreachable
                        else if (graph.deviceSync.deleteCloud()) null else unreachable
                    }
                }, primary = what == "change", danger = what == "delete", tag = "sync_cloud_confirm")
                ActionButton(t("Cancel"), { confirm = null }, tag = "sync_cloud_cancel")
            }
        }
    }
    note?.let { Caption(it) }
}

/**
 * Joining a sync code, typed with the remote or sent from a phone. [onJoined] gets the answer; playlists that came
 * without their logins (not synced, the default) are offered for editing here.
 */
@Composable
internal fun CloudJoin(
    onJoined: suspend (SyncResult) -> Unit,
    /** The code field takes the remote's focus at once (the first screen's dialog). */
    autoFocus: Boolean = false,
    /** The first screen's restore takes the other devices' setup: a new device has nothing to keep (GitHub #222). */
    direction: SyncDirection = SyncDirection.AUTO,
    onEdit: (app.tiviate.data.db.PlaylistEntity) -> Unit = run { val nav = app.tiviate.ui.LocalNavigator.current; { p -> nav.push(app.tiviate.ui.Screen.AddPlaylist(p.type, p.id)) } },
) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var missing by remember { mutableStateOf<List<app.tiviate.data.db.PlaylistEntity>>(emptyList()) }
    // A link code works once: the sync code it brought stays here, for another try when joining failed.
    val taken = remember { HashMap<String, String>() }
    val badCode = t("Enter the one-time code (10 letters and numbers, like K7QM2-XRP9D) or the sync code (16, like K7QM-2XRP-9DTA-HW4C).")
    val usedLink = t("This one-time code was used already, ran out after 10 minutes, or is mistyped. Make a new one on the other device.")
    val unreachable = t("Couldn't reach the sync server. Check the connection and try again.")
    fun join(text: String) {
        val code = app.tiviate.data.backup.SyncCode.parse(text)
        val link = if (code == null) app.tiviate.data.backup.LinkCode.parse(text) else null
        if (code == null && link == null) { error = badCode; return }
        if (busy) return
        busy = true
        error = null
        // In the app's scope: a restore goes on if the viewer leaves the screen.
        graph.appScope.launch {
            val real = code ?: link!!.let { l ->
                taken[l] ?: runCatching { graph.deviceSync.takeCloudLink(l) }.getOrElse { e ->
                    scope.launch { busy = false; error = if (e is app.tiviate.data.backup.CloudMissing) usedLink else unreachable }
                    return@launch
                }.also { taken[l] = it }
            }
            val result = graph.deviceSync.joinCloud(real, direction)
            val lacking = graph.db.playlists().all().filter { it.needsLogin }
            scope.launch {
                busy = false
                error = graph.deviceSync.lastProblem.value?.takeIf { result == SyncResult.FAILED }?.let(::problemLabel)
                if (result != SyncResult.FAILED && result != SyncResult.CHOOSE) missing = lacking
                onJoined(result)
            }
        }
    }
    if (missing.isNotEmpty()) {
        Caption(t("These playlists came without their logins (\"Sync playlist logins\" is off). Enter them once on this device:"))
        missing.forEachIndexed { i, p -> NavRow(p.name, { onEdit(p) }, tag = "sync_cloud_login_$i") }
        return
    }
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    if (autoFocus) LaunchedEffect(Unit) { app.tiviate.ui.player.focusSoon(first) }
    TvTextField(t("One-time code or sync code"), typed, { typed = it.take(24) }, Modifier.focusRequester(first), tag = "sync_cloud_join_code", hint = "XXXXX-XXXXX", keyboardType = androidx.compose.ui.text.input.KeyboardType.Text)
    ActionButton(if (busy) t("Getting your setup…") else t("Join"), { join(typed) }, primary = true, tag = "sync_cloud_join")
    if (app.tiviate.ui.LocalFormFactor.current == app.tiviate.ui.FormFactor.TV) {
        app.tiviate.ui.components.PhonePanel(app.tiviate.data.PhoneLink.Form.SYNC_CODE, { f -> f["sync_code"]?.let { scope.launch { typed = it; join(it) } } }, Modifier.fillMaxWidth())
    }
    error?.let { Caption(it) }
}

/** The first screen's "Restore with a sync code": the setup of the viewer's other devices comes to this one. */
@Composable
internal fun SyncCodeDialog(onClose: () -> Unit) {
    val graph = LocalGraph.current
    val nav = app.tiviate.ui.LocalNavigator.current
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    var lacking by remember { mutableStateOf(false) }
    // Its own window over the first screen, like "Restore a backup": room for the phone panel, and the remote stays in it.
    androidx.compose.ui.window.Dialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().backdrop().testTag("sync_code_dialog"), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 1000.dp).fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 32.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        Text(t("Restore with a sync code"), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
        if (!lacking) Caption(t("On one of your other devices, open Settings → Sync and choose \"Link a device with a one-time code\", then enter that code here (its sync code works too). Their playlists, favourites and settings come to this one."))
        CloudJoin(
            autoFocus = true,
            direction = SyncDirection.TAKE,
            onJoined = { result ->
                if (result == SyncResult.FAILED) return@CloudJoin
                // As after restoring a backup: the screens start again with the setup.
                val ready = graph.db.playlists().all().none { it.needsLogin }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { if (ready) activity?.recreate() else lacking = true }
            },
            onEdit = { p -> nav.replaceAll(app.tiviate.ui.Screen.Player); nav.push(app.tiviate.ui.Screen.AddPlaylist(p.type, p.id)) },
        )
        if (lacking) ActionButton(t("Later"), { activity?.recreate() }, tag = "sync_code_later")
        }
      }
    }
}

/** This device's code for the others, and the devices on the Wi-Fi to sync with (each needs the code it shows). */
@Composable
private fun WifiSync(onSync: (SyncStore) -> Unit) {
    val graph = LocalGraph.current
    val host = remember { graph.deviceSync.host() }
    var hosting by remember { mutableStateOf(false) }
    DisposableEffect(host) {
        hosting = host.start()
        onDispose { host.stop() }
    }
    val code by host.code.collectAsStateWithLifecycle()
    val peers by remember { graph.deviceSync.peers(host.name) }.collectAsStateWithLifecycle(emptyList())
    var picked by remember { mutableStateOf<app.tiviate.data.backup.DeviceSyncManager.Peer?>(null) }
    var theirCode by remember { mutableStateOf("") }
    // Design A: this device's code, the search and the devices found sit in the panel under "Way to sync".
    if (hosting) {
        InfoRow(tf("This device (%s), code:", host.name), caption = t("Open Settings → Sync on the other device too, on the same Wi-Fi.")) {
            Text(code, modifier = Modifier.testTag("sync_wifi_code"), style = AppTextStyle(color = Tokens.Cyan, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp))
        }
    } else {
        Caption(t("Open Settings → Sync on the other device too, on the same Wi-Fi."))
    }
    if (peers.isEmpty()) InfoRow(t("Looking for other devices…"), color = Tokens.TextSecondary)
    peers.forEachIndexed { i, p ->
        NavRow(tf("Sync with %s", p.name), { picked = p; theirCode = "" }, tag = "sync_peer_$i")
    }
    picked?.let { p ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TvTextField(tf("The code %s shows", p.name), theirCode, { theirCode = it.filter(Char::isDigit).take(app.tiviate.data.PhoneLink.MAX_CODE) }, tag = "sync_peer_code",
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
            ActionButton(t("Sync"), {
                // 4 digits for the random code, 6 or more for a fixed one.
                if (theirCode.length == 4 || theirCode.length >= app.tiviate.data.PhoneLink.MIN_FIXED_CODE) onSync(LanStore(graph.http, p.address, theirCode, p.name))
            }, tag = "sync_peer_go", primary = true)
        }
    }
}

/** The viewer's own Google key (docs/API_KEYS.md), then sign-in with a code on another device. */
@Composable
private fun DriveSync() {
    val graph = LocalGraph.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var clientId by remember(settings.syncDriveClientId) { mutableStateOf(settings.syncDriveClientId.orEmpty()) }
    var secret by remember(settings.syncDriveClientSecret) { mutableStateOf(settings.syncDriveClientSecret.orEmpty()) }
    var code by remember { mutableStateOf<DriveCode?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    Caption(t("Your setup goes to a \"Tiviate\" folder in your own Google Drive; the app sees only the files it made. It needs a free key from your own Google account: see \"Sync with Google Drive\" in docs/API_KEYS.md on the project page."))
    TvTextField(t("Client ID"), clientId, { clientId = it.trim() }, tag = "sync_drive_client_id")
    TvTextField(t("Client secret"), secret, { secret = it.trim() }, tag = "sync_drive_secret", password = true)
    // GitHub #197 (Romerski): the client ID and secret are long to type with a remote, on each TV: from the phone instead.
    if (settings.syncDriveRefresh == null && app.tiviate.ui.LocalFormFactor.current == app.tiviate.ui.FormFactor.TV) {
        app.tiviate.ui.components.PhonePanel(app.tiviate.data.PhoneLink.Form.KEYS, { f ->
            graph.settings.update { it.withPhoneKeys(f) }
            f["drive_id"]?.trim()?.ifEmpty { null }?.let { clientId = it }
            f["drive_secret"]?.trim()?.ifEmpty { null }?.let { secret = it }
        }, Modifier.fillMaxWidth())
    }
    if (settings.syncDriveRefresh == null) {
        ActionButton(t("Sign in with Google"), {
            graph.appScope.launch {
                graph.settings.update { it.copy(syncDriveClientId = clientId.ifEmpty { null }, syncDriveClientSecret = secret.ifEmpty { null }) }
                error = null
                code = runCatching { DriveAuth(graph.http, clientId, secret).start() }.onFailure { e -> error = t("Google refused the key. Check the client ID and secret.") + (e.message?.let { "\n($it)" } ?: "") }.getOrNull()
            }
        }, tag = "sync_drive_sign_in", primary = true)
    } else {
        NavRow(t("Sign out"), { graph.appScope.launch { graph.settings.update { it.copy(syncDriveRefresh = null) } } }, tag = "sync_drive_sign_out", caption = t("Signed in to Google Drive."))
    }
    code?.let { c ->
        Text(tf("On your phone or computer, open %s and enter:", c.url), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
        Text(c.userCode, modifier = Modifier.testTag("sync_drive_code"), style = AppTextStyle(color = Tokens.Cyan, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp))
        app.tiviate.ui.components.QrImage(c.url, 120.dp)
        LaunchedEffect(c) {
            val auth = DriveAuth(graph.http, clientId, secret)
            while (System.currentTimeMillis() < c.expiresAtMs) {
                delay(c.intervalSec * 1000L)
                val refresh = runCatching { auth.poll(c) }.getOrElse { error = t("Sign-in was cancelled or took too long."); null }
                if (refresh != null) {
                    graph.settings.update { it.copy(syncDriveRefresh = refresh) }
                    code = null
                    return@LaunchedEffect
                }
                if (error != null) { code = null; return@LaunchedEffect }
            }
            code = null
        }
    }
    error?.let { Caption(it) }
}

@Composable
private fun WebDavSync() {
    val graph = LocalGraph.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var url by remember(settings.syncWebdavUrl) { mutableStateOf(settings.syncWebdavUrl.orEmpty()) }
    var user by remember(settings.syncWebdavUser) { mutableStateOf(settings.syncWebdavUser.orEmpty()) }
    var pass by remember(settings.syncWebdavPass) { mutableStateOf(settings.syncWebdavPass.orEmpty()) }
    Caption(t("A WebDAV folder you have: Nextcloud, ownCloud, a NAS or a router."))
    TvTextField(t("Folder address"), url, { url = it.trim() }, tag = "sync_webdav_url", hint = "https://cloud.example.com/remote.php/dav/files/you/Tiviate")
    TvTextField(t("Username"), user, { user = it.trim() }, tag = "sync_webdav_user", keyboardType = androidx.compose.ui.text.input.KeyboardType.Text)
    TvTextField(t("Password"), pass, { pass = it }, tag = "sync_webdav_pass", password = true)
    ActionButton(t("Save"), {
        graph.appScope.launch { graph.settings.update { it.copy(syncWebdavUrl = url.ifEmpty { null }, syncWebdavUser = user.ifEmpty { null }, syncWebdavPass = pass.ifEmpty { null }) } }
    }, tag = "sync_webdav_save", primary = true)
}

/** A folder from Android's picker; another app (Syncthing, Dropbox, OneDrive…) or a USB drive carries it to the other devices. */
@Composable
private fun FolderSync() {
    val graph = LocalGraph.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var note by remember { mutableStateOf<String?>(null) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            graph.appScope.launch { graph.settings.update { it.copy(syncFolder = uri.toString()) } }
        }
    }
    Caption(t("A folder another app keeps the same on your devices (Syncthing, Dropbox, OneDrive), or a USB drive you move."))
    NavRow(
        t("Choose a folder"), { runCatching { picker.launch(null) }.onFailure { note = t("This device can't pick a folder.") } }, tag = "sync_folder_pick",
        caption = note ?: settings.syncFolder?.let { android.net.Uri.parse(it).lastPathSegment.orEmpty() },
    )
}

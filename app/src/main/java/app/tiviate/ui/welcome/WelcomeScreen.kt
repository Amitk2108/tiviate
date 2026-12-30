package app.tiviate.ui.welcome

import app.tiviate.ui.theme.AppTextStyle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Router
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.APP_NAME
import app.tiviate.R
import app.tiviate.data.db.PlaylistType
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.launch

/** The first screen: pick how the provider's playlist comes in, or restore a backup (design 1, "Expressive split"). */
@Composable
fun WelcomeScreen() {
    val nav = LocalNavigator.current
    val first = remember { FocusRequester() }
    val graph = app.tiviate.ui.LocalGraph.current
    val context = LocalContext.current
    var note by remember { mutableStateOf<String?>(null) }
    // Back from a reinstall or a new TV: a backup brings the playlists and settings back (GitHub discussion #15).
    val latest by produceState<app.tiviate.data.backup.BackupFile?>(null) {
        value = runCatching { app.tiviate.data.backup.BackupFiles.list(context).firstOrNull() }.getOrNull()
    }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) graph.restoreRequest.value = uri // the restore dialog asks before anything is replaced
    }
    val openPicker: () -> Unit = {
        runCatching { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.onFailure { note = t("This device can't pick a file.") }
    }
    var browsing by remember { mutableStateOf(false) }
    var joining by remember { mutableStateOf(false) }
    val onTv = app.tiviate.ui.LocalFormFactor.current == app.tiviate.ui.FormFactor.TV
    val restore: @Composable () -> Unit = {
        latest?.let { f ->
            ActionButton(t("Restore") + ": " + f.name.substringAfter("-backup-").removeSuffix(".json"), { graph.restoreRequest.value = f.uri }, tag = "welcome_restore_latest", icon = Icons.Rounded.Restore)
        }
        // TVs: Tiviate's own folders, which the remote can use (Reddit, Sir-3842: Fire TV's picker showed the file but couldn't select it).
        ActionButton(t("Restore a backup"), { if (onTv) browsing = true else openPicker() }, tag = "welcome_restore", icon = Icons.Rounded.Restore)
        // Cloud sync (owner, 24 Dec): the other devices' setup, encrypted, from their sync code.
        ActionButton(t("Restore with a sync code"), { joining = true }, tag = "welcome_sync_code", icon = Icons.Rounded.Key)
        // Reddit (NoAmoeba3464): set up one box, then sync the others, without adding a playlist on each first.
        ActionButton(t("Sync from another device"), { app.tiviate.ui.settings.settingsOpenSection("Sync"); nav.push(Screen.Settings) }, tag = "welcome_sync", icon = Icons.Rounded.Sync)
    }
    if (joining) app.tiviate.ui.settings.SyncCodeDialog { joining = false }
    if (browsing) BackupBrowserDialog({ browsing = false; graph.restoreRequest.value = it }, { browsing = false }) { browsing = false; openPicker() }
    val caption = note ?: t("New device or a reinstall? Your playlists and settings come back.")
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // A new viewer or a store reviewer sees Tiviate working before they have a playlist of their own.
    val demo: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ActionButton(t("Try free demo channels"), {
                scope.launch { nav.push(Screen.Syncing(graph.playlists.addDemo(t("Demo: free open movies")))) }
            }, tag = "welcome_demo", icon = Icons.Rounded.PlayCircle)
            Text(t("Open movies from the Blender Foundation (CC BY). Delete the Demo playlist like any other."), Modifier.padding(start = 4.dp), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 12.5.sp, lineHeight = 18.sp))
        }
    }
    val sources: @Composable (Dp, Boolean) -> Unit = { height, phone ->
        val gap = if (phone) 12.dp else 16.dp
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            // Both cards of a row grow together when a title wraps (narrow tablets, phones held sideways).
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                SourceCard(Icons.Rounded.Link, t("M3U link"), t("Paste a playlist web address"), Modifier.weight(1f).focusRequester(first), height, phone, primary = true) { nav.push(Screen.AddPlaylist(PlaylistType.M3U_URL)) }
                SourceCard(Icons.Rounded.Key, t("Xtream Codes"), t("Server, username and password"), Modifier.weight(1f), height, phone) { nav.push(Screen.AddPlaylist(PlaylistType.XTREAM)) }
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                SourceCard(Icons.Rounded.Router, t("Stalker portal"), t("Portal address and MAC"), Modifier.weight(1f).testTag("welcome_stalker"), height, phone) { nav.push(Screen.AddPlaylist(PlaylistType.STALKER)) }
                SourceCard(Icons.Rounded.Description, t("Local file"), t("An .m3u file on this device"), Modifier.weight(1f), height, phone) { nav.push(Screen.AddPlaylist(PlaylistType.M3U_FILE)) }
            }
        }
    }
    // Scrolls when the screen is short (a phone held sideways); otherwise fills it.
    BoxWithConstraints(Modifier.fillMaxHeight().fillMaxWidth().testTag("welcome_screen")) {
        val minHeight = maxHeight
        if (LocalConfiguration.current.screenWidthDp < 720) {
            // Phones: one column, Restore at the bottom.
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = minHeight).padding(horizontal = 24.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Logo(64.dp)
                    Headline(40.sp, Modifier.padding(top = 12.dp))
                    Text(t("Add the playlist from your TV provider to start watching. Tiviate is a player only and includes no channels."), Modifier.padding(top = 14.dp), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 14.5.sp, lineHeight = 21.sp))
                    Text(t("Add your playlist"), Modifier.padding(top = 28.dp, bottom = 10.dp), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium))
                    sources(136.dp, true)
                    Box(Modifier.padding(top = 16.dp)) { demo() }
                }
                Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    restore()
                    Text(caption, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 12.5.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center))
                }
            }
        } else {
            // TV and tablets: the welcome on the left, the four sources on the right.
            Row(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = minHeight).padding(horizontal = 56.dp, vertical = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Logo(76.dp)
                    Headline(46.sp, Modifier.padding(top = 14.dp))
                    Text(t("Add the playlist from your TV provider to start watching. Tiviate is a player only and includes no channels."), Modifier.padding(top = 16.dp).widthIn(max = 330.dp), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, lineHeight = 22.sp))
                    // Wraps: with "Sync from another device" beside Restore, one row cut the last button's words.
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 28.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { restore() }
                    Text(caption, Modifier.padding(top = 10.dp, start = 4.dp).widthIn(max = 320.dp), style = AppTextStyle(color = Tokens.TextSecondary, fontSize = 12.5.sp, lineHeight = 18.sp))
                }
                Column(Modifier.weight(1.3f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    sources(160.dp, false)
                    demo()
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

@Composable
private fun Logo(size: Dp) {
    // The logo layer of the adaptive icon has empty space around it: shift it so the mark lines up with the text.
    Image(painterResource(R.mipmap.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(size).offset(x = -size * 0.16f))
}

@Composable
private fun Headline(fontSize: TextUnit, modifier: Modifier) {
    val (text, nameAt) = brandTitle(t("Welcome to Tiviate"), APP_NAME)
    val styled = buildAnnotatedString {
        append(text)
        if (nameAt >= 0) addStyle(SpanStyle(color = Tokens.Cyan), nameAt, nameAt + APP_NAME.length)
    }
    Text(styled, modifier, style = AppTextStyle(color = Tokens.Text, fontSize = fontSize, lineHeight = fontSize * 1.04f, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.025).em))
}

/**
 * "Welcome to Tiviate" → "Welcome to\nTiviate", and where the app's name starts (-1: not found), for the accent colour.
 * The name goes on its own line only when the sentence ends with it; languages that put it first keep one line.
 */
internal fun brandTitle(text: String, name: String): Pair<String, Int> {
    val at = text.lastIndexOf(name)
    if (at <= 0 || text.substring(at + name.length).any { it.isLetter() }) return text to at
    val head = text.substring(0, at).trimEnd()
    return "$head\n${text.substring(at)}" to head.length + 1
}

/** A source card: on a TV the focused one lights up (filled badge, arrow); on a touch screen M3U link stays lit. */
@Composable
private fun SourceCard(icon: ImageVector, title: String, subtitle: String, modifier: Modifier, height: Dp, phone: Boolean, primary: Boolean = false, onClick: () -> Unit) {
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    var focused by remember { mutableStateOf(false) }
    val lit = if (touch) primary else focused
    val badge = if (phone) 44.dp else 52.dp
    FocusSurface(
        onClick = onClick,
        modifier = modifier.heightIn(min = height).fillMaxHeight().onFocusChanged { focused = it.isFocused },
        shape = RoundedCornerShape(if (phone) 20.dp else 22.dp),
        container = if (lit) Tokens.Focused else Tokens.Surface,
        scale = if (Tokens.FocusScale > 1f) 1.04f else 1f,
    ) {
        Column(Modifier.fillMaxHeight().fillMaxWidth().padding(if (phone) 16.dp else 20.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Box(
                    Modifier.size(badge).background(
                        if (lit) Tokens.Cyan else Tokens.Cyan.copy(alpha = 0.16f).compositeOver(Tokens.Surface),
                        if (lit) CircleShape else RoundedCornerShape(if (phone) 14.dp else 16.dp),
                    ),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, contentDescription = null, tint = if (lit) Tokens.Background else Tokens.Cyan, modifier = Modifier.size(badge / 2)) }
                if (lit && !phone) Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(22.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(if (phone) 3.dp else 4.dp)) {
                Text(title, maxLines = 2, style = AppTextStyle(color = Tokens.Text, fontSize = if (phone) 17.sp else 20.sp, fontWeight = FontWeight.Bold))
                Text(subtitle, maxLines = 2, style = AppTextStyle(color = if (lit) Tokens.Text.copy(alpha = 0.85f) else Tokens.TextSecondary, fontSize = if (phone) 12.5.sp else 13.sp, lineHeight = if (phone) 17.sp else 18.sp))
            }
        }
    }
}

package app.tiviate.ui.welcome

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.R
import app.tiviate.data.db.PlaylistType
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.t

@Composable
fun WelcomeScreen() {
    val nav = LocalNavigator.current
    val first = remember { FocusRequester() }
    Column(
        Modifier.fillMaxSize().padding(Tokens.SafeMargin).testTag("welcome_screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(painterResource(R.mipmap.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(112.dp)) // the logo layer of the adaptive icon (the icon itself is XML)
        Spacer(Modifier.height(16.dp))
        Text(t("Welcome to Tiviate"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
        Spacer(Modifier.height(8.dp))
        Text(
            t("Add the playlist from your TV provider to start watching. Tiviate is a player only and includes no channels."),
            style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, textAlign = TextAlign.Center),
            modifier = Modifier.widthIn(max = 560.dp),
        )
        Spacer(Modifier.height(32.dp))
        // TV and tablets: the four cards side by side. Phones: one card per row, full width.
        val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 720
        val cards: @Composable (Modifier) -> Unit = { m ->
            SourceCard(t("M3U link"), t("Paste a playlist web address"), m.focusRequester(first)) { nav.push(Screen.AddPlaylist(PlaylistType.M3U_URL)) }
            SourceCard(t("Xtream Codes"), t("Server, username and password"), m) { nav.push(Screen.AddPlaylist(PlaylistType.XTREAM)) }
            SourceCard(t("Stalker portal"), t("Portal address and MAC"), m.testTag("welcome_stalker")) { nav.push(Screen.AddPlaylist(PlaylistType.STALKER)) }
            SourceCard(t("Local file"), t("An .m3u file on this device"), m) { nav.push(Screen.AddPlaylist(PlaylistType.M3U_FILE)) }
        }
        if (narrow) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) { cards(Modifier.fillMaxWidth().height(96.dp)) }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) { cards(Modifier.width(196.dp).height(118.dp)) }
        }
        // Back from a reinstall or a new TV: a backup brings the playlists and settings back (GitHub discussion #15).
        Spacer(Modifier.height(24.dp))
        val graph = app.tiviate.ui.LocalGraph.current
        val context = androidx.compose.ui.platform.LocalContext.current
        var note by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
        val latest by androidx.compose.runtime.produceState<app.tiviate.data.backup.BackupFile?>(null) {
            value = runCatching { app.tiviate.data.backup.BackupFiles.list(context).firstOrNull() }.getOrNull()
        }
        val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) graph.restoreRequest.value = uri // the restore dialog asks before anything is replaced
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            latest?.let { f ->
                app.tiviate.ui.components.ActionButton(t("Restore") + ": " + f.name.removePrefix("tiviate-backup-").removeSuffix(".json"), { graph.restoreRequest.value = f.uri }, tag = "welcome_restore_latest")
            }
            app.tiviate.ui.components.ActionButton(t("Restore a backup"), {
                runCatching { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.onFailure { note = t("This device can't pick a file.") }
            }, tag = "welcome_restore")
        }
        note?.let { Text(it, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

@Composable
private fun SourceCard(title: String, subtitle: String, modifier: Modifier, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, modifier = modifier) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            Text(subtitle, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        }
    }
}

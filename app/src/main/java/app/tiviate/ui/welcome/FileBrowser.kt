package app.tiviate.ui.welcome

import app.tiviate.ui.theme.backdrop
import app.tiviate.ui.theme.AppTextStyle
import app.tiviate.ui.components.ListFocusRoom
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.tv.material3.Text
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.theme.Tokens
import java.io.File
import app.tiviate.ui.t

/**
 * Minimal file browser for devices without a system document picker (most Fire TV models).
 * Lists folders and .m3u/.m3u8 files on shared storage.
 */
@Composable
fun FileBrowser(
    onPicked: (String) -> Unit,
    onCancel: () -> Unit,
    title: String? = null,
    extensions: Set<String> = setOf("m3u", "m3u8"),
    systemPicker: (() -> Unit)? = null,
    start: File? = null,
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE) }
    // Up to /storage, where USB drives and SD cards are (report #154), when the device lets Tiviate list it. Looked
    // at again once storage access is allowed: before that /storage looks empty (report #162, Android 9).
    val root = remember(granted) { File("/storage").takeIf { it.listFiles()?.isNotEmpty() == true } ?: Environment.getExternalStorageDirectory() }
    var dir by remember { mutableStateOf(start?.takeIf { it.isDirectory } ?: File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS).takeIf { it.isDirectory } ?: Environment.getExternalStorageDirectory()) }
    // USB drives and cards, wherever the box mounts them, one press away from any folder.
    val drives = remember(granted) { storageRoots(listOf(File("/storage"), File("/mnt/usb"), File("/mnt/media_rw"))) }

    val entries = remember(dir, granted) {
        dir.listFiles().orEmpty()
            .filter { it.isDirectory || it.extension.lowercase() in extensions }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
    }

    Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title ?: t("Choose a playlist file"), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
        Text(dir.absolutePath, style = AppTextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        if (!granted) Text(t("Allow storage access to browse files."), style = AppTextStyle(color = Tokens.Danger, fontSize = Tokens.BodySize))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = ListFocusRoom) {
            if (dir != root && dir.parentFile != null) {
                item(key = "..") { Entry("⬆  Up one folder") { dir.parentFile?.let { dir = it } } } // two quick presses reached the top (crash report #261)
            }
            items(drives.filter { it != dir }, key = { "drive:" + it.absolutePath }) { d -> Entry("💾  ${d.name}") { dir = d } }
            items(entries, key = { it.absolutePath }) { f ->
                Entry(if (f.isDirectory) "📁  ${f.name}" else "📄  ${f.name}") {
                    if (f.isDirectory) dir = f else onPicked(f.absolutePath)
                }
            }
        }
        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton(t("Cancel"), onClick = onCancel)
            systemPicker?.let { ActionButton(t("Choose a file…"), onClick = it, tag = "browser_system_picker") }
        }
    }
}

/**
 * A backup to restore, picked with the remote: Fire TV's own file picker shows the file but can't select it (Reddit,
 * Sir-3842). [systemPicker] stays one press away for TVs that don't let apps list Download (Android 13+).
 */
@Composable
fun BackupBrowserDialog(onPicked: (android.net.Uri) -> Unit, onCancel: () -> Unit, systemPicker: () -> Unit) {
    androidx.compose.ui.window.Dialog(onCancel, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().backdrop()) {
            // Opens where "Back up now" saves: Download/Tiviate, or Documents/Tiviate where Download isn't allowed.
            val saved = remember { listOf(Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_DOCUMENTS).map { File(Environment.getExternalStoragePublicDirectory(it), app.tiviate.APP_NAME) }.firstOrNull { it.isDirectory } }
            FileBrowser({ onPicked(android.net.Uri.fromFile(File(it))) }, onCancel, t("Restore a backup"), setOf("json"), systemPicker, saved)
        }
    }
}

/** The folders of USB drives and memory cards under [bases] that can be read (not the phone's own storage). */
internal fun storageRoots(bases: List<File>): List<File> =
    bases.flatMap { base -> base.listFiles().orEmpty().filter { it.isDirectory && it.name != "emulated" && it.name != "self" && it.canRead() } }
        .sortedBy { it.name.lowercase() }

@Composable
private fun Entry(label: String, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, modifier = Modifier.fillMaxWidth(), scale = 1.01f) {
        Text(label, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = AppTextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
    }
}

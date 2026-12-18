package app.tiviate.ui.welcome

import app.tiviate.ui.minimalTouchTarget
import app.tiviate.ui.components.ListFocusRoom
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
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
fun FileBrowser(onPicked: (String) -> Unit, onCancel: () -> Unit) {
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
    var dir by remember { mutableStateOf(File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS).takeIf { it.isDirectory } ?: Environment.getExternalStorageDirectory()) }
    // USB drives and cards, wherever the box mounts them, one press away from any folder.
    val drives = remember(granted) { storageRoots(listOf(File("/storage"), File("/mnt/usb"), File("/mnt/media_rw"))) }

    val entries = remember(dir, granted) {
        dir.listFiles().orEmpty()
            .filter { it.isDirectory || it.extension.lowercase() in setOf("m3u", "m3u8") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
    }

    Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
        Text(t("Choose a playlist file"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
        Text(dir.absolutePath, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        if (!granted) Text(t("Allow storage access to browse files."), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.BodySize))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 6.dp), contentPadding = ListFocusRoom) {
            if (dir != root && dir.parentFile != null) {
                item(key = "..") { Entry("⬆  Up one folder") { dir = dir.parentFile!! } }
            }
            items(drives.filter { it != dir }, key = { "drive:" + it.absolutePath }) { d -> Entry("💾  ${d.name}") { dir = d } }
            items(entries, key = { it.absolutePath }) { f ->
                // Minimalist: no folder and file glyphs (files keep their .m3u name); drives and Up keep theirs.
                Entry(if (Tokens.minimal) f.name else if (f.isDirectory) "📁  ${f.name}" else "📄  ${f.name}") {
                    if (f.isDirectory) dir = f else onPicked(f.absolutePath)
                }
            }
        }
        ActionButton(t("Cancel"), onClick = onCancel, modifier = Modifier.minimalTouchTarget())
    }
}

/** The folders of USB drives and memory cards under [bases] that can be read (not the phone's own storage). */
internal fun storageRoots(bases: List<File>): List<File> =
    bases.flatMap { base -> base.listFiles().orEmpty().filter { it.isDirectory && it.name != "emulated" && it.name != "self" && it.canRead() } }
        .sortedBy { it.name.lowercase() }

@Composable
private fun Entry(label: String, onClick: () -> Unit) {
    if (Tokens.minimal) {
        // Minimalist: a compact square-ish row, 48 dp tall at least on touch screens.
        val touch = app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
        FocusSurface(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = if (touch) 48.dp else Tokens.RowMinHeight), shape = Tokens.SmallShape, container = androidx.compose.ui.graphics.Color.Transparent, scale = 1.01f) {
            Text(label, modifier = Modifier.align(androidx.compose.ui.Alignment.CenterStart).padding(horizontal = Tokens.RowPadH, vertical = Tokens.RowPadV), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
        }
        return
    }
    FocusSurface(onClick = onClick, modifier = Modifier.fillMaxWidth(), scale = 1.01f) {
        Text(label, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
    }
}

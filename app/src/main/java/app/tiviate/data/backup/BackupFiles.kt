package app.tiviate.data.backup

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A backup file found on the TV. */
data class BackupFile(val name: String, val uri: Uri, val modifiedMs: Long)

/**
 * Backups live in the TV's Download/Tiviate folder, so they survive reinstalling Tiviate. Android 10+
 * lists only the files this install wrote; older ones are opened with "Choose a file…" (system picker).
 */
object BackupFiles {
    private val FOLDER = app.tiviate.APP_NAME
    /** This build's backups first, then those of the app's other names (Android 9 and older let one app read another's). */
    private val FOLDERS = (listOf(FOLDER) + app.tiviate.APP_NAMES).distinct()
    private val PREFIXES = FOLDERS.map { it.lowercase() + "-backup-" }
    private fun isBackup(name: String) = PREFIXES.any { name.startsWith(it) } && name.endsWith(".json")

    fun newName(nowMs: Long = System.currentTimeMillis()): String =
        PREFIXES.first() + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date(nowMs)) + ".json"

    /** Writes [json]; returns where it went ("Download/Tiviate/…", or Tiviate's own folder on a TV that refuses that). */
    suspend fun save(context: Context, json: String): String = withContext(Dispatchers.IO) {
        val name = newName()
        try {
            saveInDownload(context, name, json)
        } catch (e: Exception) {
            // Some TVs' media store has no Downloads collection and no permission helps ("Unknown URL
            // content://media/external/downloads", Reddit, 7 Dec 2026): Tiviate's own folder, which needs none.
            app.tiviate.data.EventLog.note("Backup", "Download refused (${e.message}); saved in Tiviate's own folder")
            File(ownFolder(context).apply { mkdirs() }, name).writeText(json)
            if (context.getExternalFilesDir(null) != null) "Android/data/${context.packageName}/files/$FOLDER/$name" else name
        }
    }

    /** Where backups go when Download is refused; uninstalling Tiviate removes it. */
    private fun ownFolder(context: Context) = File(context.getExternalFilesDir(null) ?: context.filesDir, FOLDER)

    private fun saveInDownload(context: Context, name: String, json: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create file")
            context.contentResolver.openOutputStream(uri)!!.use { it.write(json.toByteArray()) }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
            File(dir, name).writeText(json)
        }
        return "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/$name"
    }

    /** Backups in Download/<name> and in the app's own folder (this name's, then the others'), newest first. */
    suspend fun list(context: Context): List<BackupFile> = withContext(Dispatchers.IO) {
        val base = ownFolder(context).parentFile
        val own = FOLDERS.flatMap { File(base, it).listFiles { f -> isBackup(f.name) }.orEmpty().toList() }
            .map { BackupFile(it.name, Uri.fromFile(it), it.lastModified()) }
        (inDownload(context) + own).sortedByDescending { it.modifiedMs }
    }

    private fun inDownload(context: Context): List<BackupFile> =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val out = ArrayList<BackupFile>()
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.DATE_MODIFIED),
                    PREFIXES.joinToString(" OR ") { "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?" }, PREFIXES.map { "$it%" }.toTypedArray(),
                    "${MediaStore.Downloads.DATE_MODIFIED} DESC",
                )?.use { c ->
                    while (c.moveToNext()) {
                        val uri = android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0))
                        out += BackupFile(c.getString(1), uri, c.getLong(2) * 1000)
                    }
                }
                out
            } else {
                @Suppress("DEPRECATION")
                val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                FOLDERS.flatMap { File(downloads, it).listFiles { f -> isBackup(f.name) }.orEmpty().toList() }
                    .sortedByDescending { it.lastModified() }.map { BackupFile(it.name, Uri.fromFile(it), it.lastModified()) }
            }
        }.getOrDefault(emptyList())

    /**
     * Deletes a listed backup (Reddit: a Delete button beside Restore). False when Android refuses: a file in Download
     * left by an earlier install of Tiviate isn't its own any more and can only go from a file manager.
     */
    suspend fun delete(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching { if (uri.scheme == "file") File(requireNotNull(uri.path)).delete() else context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
    }

    suspend fun read(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
    }
}

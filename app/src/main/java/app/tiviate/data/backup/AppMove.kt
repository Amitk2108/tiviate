package app.tiviate.data.backup

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Tiviate's viewers moving to the renamed app on Google Play (owner, 8 Dec 2026): the whole backup handed
 * straight to it, no file to find (some TVs can't save to Download). The new app opens it like a backup
 * from a file manager and offers to restore it.
 */
object AppMove {

    /** The new app's package and name. Null hides "Move everything"; set both for Tiviate's last update. */
    val newPackage: String? = null
    val newName: String? = null

    /** Opens [pkg] with the backup [json], or its Google Play page when it isn't installed. False: neither opened. */
    fun send(context: Context, json: String, pkg: String): Boolean {
        val file = File(context.cacheDir, "move/backup.json").apply { parentFile?.mkdirs(); writeText(json) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val handOver = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/json").setPackage(pkg)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val store = listOf("market://details?id=$pkg", "https://play.google.com/store/apps/details?id=$pkg").map { Intent(Intent.ACTION_VIEW, Uri.parse(it)) }
        return (listOf(handOver) + store).any { open(context, it) }
    }

    private fun open(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

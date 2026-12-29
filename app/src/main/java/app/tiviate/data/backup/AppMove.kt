package app.tiviate.data.backup

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Viewers of the GitHub build moving to TVphile on Google Play (owner, 8 Dec and 29 Dec 2026): the whole backup handed
 * straight to it, no file to find (some TVs can't save to Download). TVphile opens it like a backup from a file manager
 * and asks before restoring it. Only where Google Play is (not on Fire TV, which keeps the GitHub build).
 */
object AppMove {

    /** The Google Play build's package and name; null in the Play build itself (nothing to move to). */
    val newPackage: String? = if (app.tiviate.BuildConfig.PLAY) null else "com.amitdevstudio.couchwave"
    val newName: String? = if (app.tiviate.BuildConfig.PLAY) null else "TVphile on Google Play"

    private const val STORE = "com.android.vending"

    private fun installed(context: Context, pkg: String) =
        runCatching { context.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    /** Google Play is on this device (Fire TV and many boxes have no Play Store). */
    fun storeAvailable(context: Context) = installed(context, STORE)

    /** TVphile from Google Play is installed. */
    fun newAppInstalled(context: Context) = newPackage?.let { installed(context, it) } == true

    /** The first Google Play version that takes a whole move (device-only settings and the small stores: 1.6.0). */
    const val FIRST_FULL_MOVE_VERSION = 83L

    /** TVphile from Google Play takes everything a move brings; an older one (1.5.0) would leave some settings behind. */
    fun newAppTakesEverything(context: Context): Boolean = newPackage?.let { pkg ->
        runCatching { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(pkg, 0)) }.getOrNull()
    }?.let { it >= FIRST_FULL_MOVE_VERSION } == true

    /** [pkg]'s Google Play page. */
    fun openStore(context: Context, pkg: String): Boolean =
        listOf("market://details?id=$pkg", "https://play.google.com/store/apps/details?id=$pkg").any { open(context, Intent(Intent.ACTION_VIEW, Uri.parse(it))) }

    /** The small stores kept outside the settings that a move carries: track picks, second-player channels, rotation, sound fallbacks. */
    private val PREFS = listOf("track_picks", "second_player", "rotation", "hls_all_audio")

    /** [PREFS] and the launcher icon in use, typed like the settings ([Backup.encodeSettings]), for [Backup.toMoveJson]. */
    fun prefsJson(context: Context): org.json.JSONObject = org.json.JSONObject().apply {
        for (name in PREFS) {
            @Suppress("UNCHECKED_CAST")
            val all = context.getSharedPreferences(name, Context.MODE_PRIVATE).all.filterValues { it != null } as Map<String, Any>
            if (all.isNotEmpty()) put(name, Backup.encodeSettings(all))
        }
        put("app_icon", app.tiviate.AppIcons.current(context).key)
    }

    /** A moved setup's [prefsJson] written here; the icon changes when the app next leaves the screen (AppIcons). */
    fun restorePrefs(context: Context, json: String) {
        val root = runCatching { org.json.JSONObject(json) }.getOrNull()?.takeIf { it.optBoolean("move") } ?: return
        val prefs = root.optJSONObject("prefs") ?: return
        for (name in PREFS) {
            val values = prefs.optJSONObject(name)?.let(Backup::decodeSettings) ?: continue
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().apply {
                clear()
                for ((k, v) in values) when (v) {
                    is Boolean -> putBoolean(k, v)
                    is Int -> putInt(k, v)
                    is Long -> putLong(k, v)
                    is Float -> putFloat(k, v)
                    is String -> putString(k, v)
                    is Set<*> -> putStringSet(k, v.map { it.toString() }.toSet())
                }
            }.apply()
        }
        prefs.optString("app_icon").takeIf { it.isNotEmpty() }?.let { key ->
            app.tiviate.AppIcons.all.firstOrNull { it.key == key }?.let { app.tiviate.AppIcons.choose(context, it) }
        }
    }

    /** This copy's app page in Android's settings, where Uninstall is (no permission needed to open it). */
    fun openOwnAppSettings(context: Context): Boolean =
        open(context, Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))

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

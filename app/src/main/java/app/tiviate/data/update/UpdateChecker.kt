package app.tiviate.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/** A newer Tiviate on GitHub Releases. */
data class Release(val version: String, val apkUrl: String, val apkSize: Long, val notes: String)

/**
 * Updates for sideloaded installs: asks the project's GitHub Releases for the latest version, downloads
 * its APK and hands it to the system installer. Nothing else is sent — just one request to GitHub.
 */
object UpdateChecker {
    const val LATEST_URL = "https://api.github.com/repos/Amitk2108/tiviate/releases/latest"
    private const val DAY_MS = 24 * 3_600_000L

    const val RELEASES_URL = "https://api.github.com/repos/Amitk2108/tiviate/releases?per_page=10"

    /**
     * True when [remote] is newer than [current]. Releases are x.y.z; test builds x.y.z-test.N (GitHub pre-releases), offered
     * only with [testBuilds] ("Test builds" in Settings). A release beats its own test builds.
     */
    fun isNewer(remote: String, current: String, testBuilds: Boolean = false): Boolean {
        val r = parts(remote) ?: return false
        val c = parts(current) ?: return false
        if (r.second != null && !testBuilds) return false
        for (i in 0 until maxOf(r.first.size, c.first.size)) {
            val a = r.first.getOrElse(i) { 0 }
            val b = c.first.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        val rt = r.second
        val ct = c.second
        return when {
            rt == null -> ct != null
            ct == null -> false
            else -> rt > ct
        }
    }

    /** x.y.z → (numbers, null); x.y.z-test.N → (numbers, N); anything else → null. */
    private fun parts(v: String): Pair<List<Int>, Int?>? {
        val m = Regex("""^[vV]?(\d+(?:\.\d+)*)(?:-test\.(\d+))?$""").matchEntire(v.trim()) ?: return null
        return m.groupValues[1].split('.').map { it.toInt() } to m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt()
    }

    fun dueForCheck(enabled: Boolean, lastCheckAt: Long, nowMs: Long): Boolean = enabled && nowMs - lastCheckAt >= DAY_MS

    /** Offer [remote] unless the viewer chose "Later" for exactly that version. */
    fun shouldOffer(remote: String, current: String, skipped: String?, testBuilds: Boolean = false): Boolean =
        isNewer(remote, current, testBuilds) && remote.removePrefix("v") != skipped?.removePrefix("v")

    /** The latest release from GitHub's JSON, or null for drafts, pre-releases or a release without an APK. */
    fun parseLatest(json: String): Release? = runCatching { release(JSONObject(json), testBuilds = false) }.getOrNull()

    /** The newest release in GitHub's list (newest first); with [testBuilds], pre-releases count too. */
    fun parseNewest(json: String, testBuilds: Boolean): Release? = runCatching {
        val list = org.json.JSONArray(json)
        (0 until list.length()).firstNotNullOfOrNull { release(list.getJSONObject(it), testBuilds) }
    }.getOrNull()

    private fun release(o: JSONObject, testBuilds: Boolean): Release? {
        if (o.optBoolean("draft") || (o.optBoolean("prerelease") && !testBuilds)) return null
        val tag = o.getString("tag_name").removePrefix("v")
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                return Release(tag, a.getString("browser_download_url"), a.optLong("size"), o.optString("body"))
            }
        }
        return null
    }

    /** Reddit (SignificanceWhole512): the check "resets". GitHub answers each address 60 times an hour, shared by all behind one VPN or provider: its release page then, which has no such limit. */
    private const val PAGE_URL = "https://github.com/Amitk2108/tiviate/releases/latest"

    /** The release a link to its page names ("…/releases/tag/v1.6.2", where [PAGE_URL] leads); its size and notes aren't known. */
    internal fun fromPage(url: String): Release? {
        val tag = url.substringBefore('?').substringAfter("/releases/tag/", "").takeIf { parts(it) != null } ?: return null
        return Release(tag.removePrefix("v"), "https://github.com/Amitk2108/tiviate/releases/download/$tag/Tiviate.apk", 0, "")
    }

    suspend fun latest(http: OkHttpClient, testBuilds: Boolean = false): Release? = askApi(http, testBuilds) ?: withContext(Dispatchers.IO) {
        runCatching { http.newCall(Request.Builder().url(PAGE_URL).head().build()).execute().use { fromPage(it.request.url.toString()) } }
            .onFailure { app.tiviate.data.EventLog.note("Update", "the release page didn't answer either: ${it.javaClass.simpleName}") }.getOrNull()
    }

    private suspend fun askApi(http: OkHttpClient, testBuilds: Boolean): Release? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(if (testBuilds) RELEASES_URL else LATEST_URL).header("Accept", "application/vnd.github+json").build()
            http.newCall(req).execute().use {
                if (!it.isSuccessful) error("HTTP ${it.code}") else if (testBuilds) parseNewest(it.body.string(), testBuilds = true) else parseLatest(it.body.string())
            }
        }.onFailure { app.tiviate.data.EventLog.note("Update", "GitHub's list of releases didn't answer: ${it.javaClass.simpleName} ${it.message.orEmpty().take(60)}") }.getOrNull()
    }

    /** Downloads the APK into the app's cache; [onProgress] gets 0–100. */
    suspend fun download(context: Context, http: OkHttpClient, release: Release, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // This version's own file stays: after "Install unknown apps" was allowed, or a download left halfway, it isn't begun again.
        val file = File(dir, "Tiviate-${release.version}.apk")
        dir.listFiles()?.forEach { if (it != file) it.delete() }
        fetch(http, release, file, onProgress)
        file
    }

    /** A connection that breaks goes on where it stopped; five times without a byte more is the end of it. */
    internal suspend fun fetch(http: OkHttpClient, release: Release, file: File, onProgress: (Int) -> Unit) {
        var last = -1
        var tries = 0
        while (true) {
            val have = file.length()
            if (release.apkSize > 0 && have == release.apkSize) return onProgress(100)
            try {
                val request = Request.Builder().url(release.apkUrl).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
                http.newCall(request).execute().use { resp ->
                    if (resp.code == 416) { // nothing after what is there: not this file, or its size isn't known
                        file.delete()
                        throw java.io.IOException("HTTP 416")
                    }
                    check(resp.isSuccessful) { "HTTP ${resp.code}" }
                    // 206: the rest of it. Anything else is the whole file again.
                    var done = if (resp.code == 206) have else 0L
                    val total = release.apkSize.takeIf { it > 0 } ?: resp.body.contentLength().takeIf { it > 0 }?.plus(done) ?: 0
                    resp.body.byteStream().use { input ->
                        java.io.FileOutputStream(file, done > 0).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                                if (pct != last) { last = pct; onProgress(pct) }
                            }
                        }
                    }
                    check(total <= 0 || done <= total) { "Another file than the release's" }
                    if (total > 0 && done < total) throw java.io.IOException("Incomplete download")
                }
                return
            } catch (e: java.io.IOException) {
                tries = if (file.length() > have) 1 else tries + 1
                if (tries >= 5) throw e
                kotlinx.coroutines.delay(1_000L * tries)
            }
        }
    }

    /**
     * Opens the system installer for [apk]. On Android 8+ the TV first needs "Install unknown apps" for
     * Tiviate: when it isn't granted yet, that settings page opens instead and this returns false.
     */
    fun install(context: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val pages = listOf(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), // Fire OS: Developer options → Install unknown apps
                Intent(Settings.ACTION_SETTINGS),
            )
            for (page in pages) {
                if (runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) break
            }
            app.tiviate.data.EventLog.note("Update", "Install unknown apps isn't allowed for Tiviate yet: its settings page opened")
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        // Haier TVs (Android 14, discussion #148, report 270): a file manager answered and only showed folders.
        // The system installer is asked by name; without one, Android chooses as before.
        val named = systemInstaller(context, view)?.let { Intent(view).setComponent(it) }
        if (named == null || runCatching { context.startActivity(named) }.isFailure) context.startActivity(view)
        // The installer's own answer doesn't come back here: where the update stops, the log shows how far it got (report 477).
        app.tiviate.data.EventLog.note("Update", "installer opened: ${named?.component?.packageName ?: "Android's choice"}")
        return true
    }

    /** The system's package installer among the apps that open [view], if any. */
    internal fun systemInstaller(context: Context, view: Intent): android.content.ComponentName? =
        context.packageManager.queryIntentActivities(view, 0).map { it.activityInfo }
            .firstOrNull { it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 && "packageinstaller" in it.packageName }
            ?.let { android.content.ComponentName(it.packageName, it.name) }
}

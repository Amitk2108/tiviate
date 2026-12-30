package app.tiviate

import android.app.Application
import app.tiviate.ui.images.buildImageLoader
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class TiviateApp : Application(), SingletonImageLoader.Factory {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        // The language table's state is made here, before any screen draws: made first by a background thread (a restore)
        // while a screen was drawing, reading it closed Tiviate ("created after the snapshot was taken", restore tests).
        app.tiviate.ui.I18n.current
        app.tiviate.data.Logs.keepCrashes(this)
        app.tiviate.data.EventLog.init(this)
        graph = AppGraph(this)
        // Owner (0.7.7): useful features on by default, also for earlier installs, once.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { graph.settings.turnOnNewDefaults() }
        // A database SQLite found damaged started again (reports 337 and 483): the playlists saved from it come back.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                app.tiviate.data.db.DamageGuard.restoreRescued(this@TiviateApp, app.tiviate.data.backup.Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME)) { graph.playlists.syncChannels(it) }
            }
        }
        // A playlist deleted just before Tiviate was closed: its channels, films and guide go now (the playlist went at once).
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { graph.playlists.deleteLeftovers() } }
        // GitHub #202: quality copies named in new ways ("HD 1080 (B)") join their channel without waiting for a playlist update.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val prefs = getSharedPreferences("quality_family", MODE_PRIVATE)
            if (prefs.getInt("version", 1) < app.tiviate.core.match.QualityFamily.VERSION) runCatching {
                graph.channels.forgetQuality()
                prefs.edit().putInt("version", app.tiviate.core.match.QualityFamily.VERSION).apply()
            }
        }
        // Problems Tiviate notices go to the developer when the viewer turned automatic reports on (Settings → About).
        app.tiviate.data.EventLog.onProblem = { note ->
            graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (graph.settings.settings.first().autoCrashReports) app.tiviate.data.Reports.sendProblem(this@TiviateApp, graph.http, note)
            }
        }
        // Parental control's "Hide adult films and series" (discussion #177): the film and series lists read it from the database.
        // Settings → Sync → "Sync by itself": changes made here go out soon after (GitHub #203).
        graph.deviceSync.watchChanges()
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            graph.settings.settings.map { it.hideAdult }.distinctUntilChanged().collect { graph.library.hideAdult(it) }
        }
        // "Logos folder": its pictures are read at start and whenever another folder is picked.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            graph.settings.settings.map { it.logoFolder }.distinctUntilChanged().collect { app.tiviate.ui.components.LocalLogos.index(this@TiviateApp, it) }
        }
        // Reports 403 and 404 (Fire TV, 384 MB): Tiviate ran out of memory and the log didn't say what held it. Once the memory
        // in use passes 80 %, the log says how much and what was going on, once until it falls back.
        graph.appScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            var said = false
            var told = false
            var tight = 0
            while (true) {
                kotlinx.coroutines.delay(60_000)
                val rt = Runtime.getRuntime()
                val used = rt.totalMemory() - rt.freeMemory()
                val high = used > rt.maxMemory() / 5 * 4
                // Report 433: pictures are the memory that can go at once; the viewer is told in plain words, once, if it stays
                // nearly full (instead of Tiviate just closing).
                if (high) runCatching { coil3.SingletonImageLoader.get(this@TiviateApp).memoryCache?.clear() }
                tight = if (used > rt.maxMemory() / 10 * 9) tight + 1 else 0
                if (tight >= 2 && !told) {
                    told = true
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            this@TiviateApp,
                            app.tiviate.ui.tf("This device is low on memory (%d MB for apps). Tiviate freed what it could. Fewer guide sources or a shorter guide (Settings → TV guide) help.", (rt.maxMemory() shr 20).toInt()),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                if (high && !said) {
                    val s = graph.settings.latest
                    val engine = graph.player.engine
                    app.tiviate.data.EventLog.note(
                        "Memory", "${used shr 20} of ${rt.maxMemory() shr 20} MB in use; playing=${engine.state.value.isPlaying}, " +
                            "buffered=${kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { engine.stats().bufferedMs / 1000 }.getOrNull() }} s, " +
                            "rewind=${s.liveRewind}, buffer=${s.bufferPreset.name}",
                    )
                }
                said = high
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        app.tiviate.ui.components.LogoUrls.init(this)
        return buildImageLoader(this, graph.http)
    }
}

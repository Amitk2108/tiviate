package app.tiviate

import android.content.Context
import android.net.Uri
import android.util.Xml
import app.tiviate.data.ChannelRepository
import app.tiviate.data.PlaylistRepository
import app.tiviate.data.SettingsStore
import app.tiviate.data.ai.McpServerManager
import app.tiviate.data.ai.PendingJsonRestore
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.sync.EpgSyncer
import app.tiviate.data.sync.HttpClients
import app.tiviate.data.sync.PlaylistSyncer
import app.tiviate.player.PlayerController
import app.tiviate.ui.Screen
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient

/** Hand-wired app-wide dependencies. Created once by [TiviateApp]; everything is lazy so startup stays cheap. */
class AppGraph(context: Context) {
    private val appContext = context.applicationContext

    val db: TiviateDatabase by lazy { TiviateDatabase.create(appContext) }
    val http: OkHttpClient by lazy { HttpClients.create() }
    /** Sync between devices (Settings → Sync). */
    val deviceSync: app.tiviate.data.backup.DeviceSyncManager by lazy { app.tiviate.data.backup.DeviceSyncManager(this, appContext) }
    val settings: SettingsStore by lazy { SettingsStore.create(appContext) }
    val appScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            // e.g. storage full while saving watch history: log it, keep playing.
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("Tiviate", "Background task failed", e) },
    )
    val channels: ChannelRepository by lazy { ChannelRepository(db, sortSetting = settings.settings.map { it.channelSort }, favoritesSort = settings.settings.map { it.favoritesSort }, repeatsAsSources = settings.settings.map { it.repeatsAsSources }, plainNames = settings.settings.map { it.plainChannelNames }, qualityFirst = settings.settings.map { if (it.qualityCopiesAsOne) it.preferredQuality.rank else 0 }) }
    /** Long press of Back: return to fullscreen from anywhere (TiviMate's "Long Back"). */
    /** A channel picked on the TV home screen (playlist id, channel key), until the app opens it. */
    val openChannel = kotlinx.coroutines.flow.MutableStateFlow<Pair<Long, String>?>(null)
    /** A film or episode picked in the home screen's Watch Next row (playlist id, item key): its page opens. */
    val openTitle = kotlinx.coroutines.flow.MutableStateFlow<Pair<Long, String>?>(null)
    /** A programme reminder that is due while the app is on screen. */
    val reminderDue = kotlinx.coroutines.flow.MutableStateFlow<app.tiviate.data.Reminder?>(null)
    /** A backup file opened from a file manager: Tiviate asks whether to restore it. */
    val restoreRequest = kotlinx.coroutines.flow.MutableStateFlow<android.net.Uri?>(null)
    /** A backup or sync payload received over MCP: waits for explicit confirmation on screen. */
    val restoreJsonRequest = MutableStateFlow<PendingJsonRestore?>(null)
    /** Screen navigation requested from outside a composable (e.g. local MCP server). */
    val openScreen = MutableSharedFlow<Screen>(extraBufferCapacity = 4)
    /** Picture-in-picture requested from outside a composable (e.g. local MCP server). */
    val enterPip = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** "Who's watching?" is open (Settings → Profiles: at start and from the side menu). */
    val askProfile = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Sports → Watch in multi-view: the game's channel for the tile beside the one on screen (taken once). */
    val multiViewExtra = kotlinx.coroutines.flow.MutableStateFlow<app.tiviate.data.db.ChannelEntity?>(null)
    /** Ask Tiviate → "show these together": the channels for multi-view's tiles, in order (taken once). */
    val multiViewChannels = kotlinx.coroutines.flow.MutableStateFlow<List<app.tiviate.data.db.ChannelEntity>>(emptyList())
    val longBack = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Movies & Series (Xtream). */
    val library: app.tiviate.data.LibraryRepository by lazy { app.tiviate.data.LibraryRepository(db, http, stalker) }
    val profiles: app.tiviate.data.Profiles by lazy { app.tiviate.data.Profiles(db, settings) }
    /** "Ask Tiviate": the AI assistant with the viewer's own key (Settings → AI assistant). */
    val assistant: app.tiviate.data.ai.Assistant by lazy { app.tiviate.data.ai.Assistant(this, appContext) }
    /** Optional local MCP server for external AI assistants (Settings → AI assistant, off by default). */
    val mcp: McpServerManager by lazy { McpServerManager(this, appContext) }
    /** AI subtitles: text subtitles translated by the viewer's AI service (Settings → AI assistant, off by default). */
    val subtitleTranslator: app.tiviate.data.ai.SubtitleTranslator by lazy { app.tiviate.data.ai.SubtitleTranslator(this) }

    init { hookLiveCaptions(); hookStalkerLinks() }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun hookLiveCaptions() { app.tiviate.data.ai.LiveCaptions.graph = this }
    val meta: app.tiviate.data.MetaRepository by lazy {
        val version = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName }.getOrNull() ?: "1"
        app.tiviate.data.MetaRepository(db, http, settings, "$APP_NAME v$version")
    }

    /** Trakt and Simkl, only once the viewer connects an account (Settings → API keys); what it fetched stays out of backups. */
    val trackers: app.tiviate.data.Trackers by lazy { app.tiviate.data.Trackers(http, settings, File(appContext.noBackupFilesDir, "trackers"), BuildConfig.VERSION_NAME) }

    /** Scores and fixtures from ESPN, only once the viewer turns them on (Settings → Sports). */
    val scores: app.tiviate.data.SportsScores by lazy { app.tiviate.data.SportsScores(db, http, settings, guideVersion = { channels.guideVersion().first() }) }

    /** Stalker portals; their channels' links are made at play time, on the player's loading thread. */
    val stalker: app.tiviate.data.stalker.StalkerPortal by lazy { app.tiviate.data.stalker.StalkerPortal(http) }

    /** GitHub #142: the earlier days of a portal channel's archive, read when its programme list opens. */
    val stalkerPastDays: app.tiviate.data.stalker.StalkerPastDays by lazy { app.tiviate.data.stalker.StalkerPastDays(db) { stalker } }

    val player: PlayerController by lazy { PlayerController(appContext, http, settings, channels, appScope, reloadList = { playlists.reloadForDeadLink(it) }) }

    /** At the app's start, not the player's: a recording that starts by itself has no player (report 594). */
    private fun hookStalkerLinks() {
        app.tiviate.data.stalker.StalkerLinks.resolve = { link ->
            app.tiviate.data.stalker.StalkerLinks.link(link)?.let { l ->
                val p = kotlinx.coroutines.runBlocking { db.playlists().get(l.playlistId) }
                if (p?.url != null && p.xtreamUser != null && app.tiviate.data.stalker.StalkerLinks.refused.remove(l.playlistId)) stalker.renew(p.url, p.xtreamUser, p.xtreamPass)
                if (p?.url == null || p.xtreamUser == null) null
                else when (l.kind) {
                    // GitHub #108 (films and episodes) and #111 (the archive).
                    "vod" -> stalker.vodLink(p.url, p.xtreamUser, l.cmd, l.episode, p.userAgent, p.xtreamPass)
                    "archive" -> l.channelId?.let { ch -> l.startSec?.let { start -> stalker.archiveLink(p.url, p.xtreamUser, ch, start, p.userAgent, p.xtreamPass) } }
                    else -> stalker.link(p.url, p.xtreamUser, l.cmd, p.userAgent, p.xtreamPass, preferOwn = app.tiviate.data.stalker.StalkerLinks.prefersOwn(l))
                }
            }
        }
        app.tiviate.data.stalker.StalkerLinks.stillHere = { link ->
            app.tiviate.data.stalker.StalkerLinks.link(link)?.let { l ->
                val p = kotlinx.coroutines.runBlocking { db.playlists().get(l.playlistId) }
                if (p?.url != null && p.xtreamUser != null && !stalker.stillHere(p.url, p.xtreamUser, p.userAgent, p.xtreamPass)) {
                    app.tiviate.data.EventLog.note("Stalker", "the portal didn't answer the box's \"still here\" call")
                }
            }
        }
        app.tiviate.data.stalker.StalkerLinks.headers = { link ->
            app.tiviate.data.stalker.StalkerLinks.parse(link)?.let { (playlistId, _) ->
                val p = kotlinx.coroutines.runBlocking { db.playlists().get(playlistId) }
                if (p?.url == null || p.xtreamUser == null) null else app.tiviate.data.stalker.StalkerLinks.boxHeaders(p.url, p.xtreamUser)
            }.orEmpty()
        }
    }

    val playlists: PlaylistRepository by lazy {
        PlaylistRepository(
            db = db,
            http = http,
            playlistSyncer = PlaylistSyncer(db, http, openLocal = ::openLocal, skipHiddenGroups = { settings.settings.first().skipHiddenGroups }, oneNumberForRepeats = { settings.settings.first().oneNumberForRepeats }, plainNames = { settings.settings.first().plainChannelNames }, looseGuideMatch = { settings.settings.first().looseGuideMatch }, guideIdOnly = { settings.settings.first().guideIdOnly }, stalker = stalker, lockedGroups = { settings.settings.first().lockedGroups }),
            epgSyncer = EpgSyncer(db, http, newPullParser = { Xml.newPullParser() }, pastDays = { settings.settings.first().epgPastDays }, descriptions = { settings.settings.first().guideDescriptions }, looseMatch = { settings.settings.first().looseGuideMatch }, idOnlyMatch = { settings.settings.first().guideIdOnly }, channelOffsets = { app.tiviate.data.GuideOffsets.decode(settings.settings.first().guideOffsets) }, stalker = stalker),
            librarySyncer = app.tiviate.data.sync.LibrarySyncer(db, http, stalker = stalker),
            scope = appScope,
            stalker = stalker,
            appUpdatedAt = { appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime },
            plainNames = { settings.settings.first().plainChannelNames },
        )
    }

    private fun openLocal(uri: String): InputStream = when {
        uri.startsWith("content://") -> requireNotNull(appContext.contentResolver.openInputStream(Uri.parse(uri))) { "Cannot open $uri" }
        // The demo playlist ships with the app, so it also opens on a device it was synced or restored to.
        uri.startsWith(PlaylistRepository.ASSET_PREFIX) -> appContext.assets.open(uri.removePrefix(PlaylistRepository.ASSET_PREFIX))
        else -> File(uri.removePrefix("file://")).inputStream()
    }
}

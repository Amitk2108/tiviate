package app.tiviate.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.tiviate.data.AppSettings
import app.tiviate.data.ChannelRepository
import app.tiviate.data.PlaylistChannel
import app.tiviate.data.SettingsStore
import app.tiviate.core.catchup.Catchup
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.sync.HttpClients
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Starts the engine key of a film, an episode or a recording: what the engine plays as a file, not as live TV. */
internal const val VOD_KEY = "vod:"

/**
 * App-wide owner of the single player. The guide preview and fullscreen use the same engine, so
 * opening a channel from the preview never reconnects — important for providers that allow only
 * one connection.
 */
class PlayerController(
    private val context: Context,
    private val http: OkHttpClient,
    private val settingsStore: SettingsStore,
    private val channels: ChannelRepository,
    private val scope: CoroutineScope,
    /** Loads a playlist again because one of its links is dead; false when that wasn't done. */
    private val reloadList: suspend (Long) -> Boolean = { false },
) {
    private var engineOrNull: Media3Engine? = null
    private var settings = AppSettings()

    private val _previous = MutableStateFlow<ChannelEntity?>(null)
    /** The channel watched before the current one ("Previous channel"). */
    val previous: StateFlow<ChannelEntity?> = _previous

    /** True while the fullscreen player is on screen (picture-in-picture on Home only applies there). */
    /** The video is in view (fullscreen, or on top of the phone's Live screen): Home may switch to picture-in-picture. */
    @Volatile var fullscreenVisible: Boolean = false

    /** Picture-in-picture is showing; the player screen hides its panels then. */
    val inPip = MutableStateFlow(false)

    val pipOnHome: Boolean get() = settings.pipOnHome

    val backgroundPlayback: Boolean get() = settings.backgroundPlayback

    private val _current = MutableStateFlow<ChannelEntity?>(null)
    val current: StateFlow<ChannelEntity?> = _current

    private val _playingFrom = MutableStateFlow<PlaylistChannel?>(null)
    /** The stream on screen comes from this other playlist ([current] couldn't play); null = the channel's own link. */
    val playingFrom: StateFlow<PlaylistChannel?> = _playingFrom

    /** This tune's failover: links tried (with their other format), what failed, the own link's issue, copies played. */
    private val tried = HashSet<String>()
    private val attempts = ArrayList<String>()
    private var ownIssue: PlaybackIssue? = null
    private var copies = 0
    /** Channels whose own link failed, and the copy that took over: later tunes go straight to it (until Home or "Try again"). */
    private val movedTo = HashMap<Long, PlaylistChannel>()
    /** Each playlist's server and backup addresses (Xtream), read when one of its channels is tuned: a failing link needs them at once. */
    private val servers = java.util.concurrent.ConcurrentHashMap<Long, Pair<String, String>>()

    private var historyJob: Job? = null

    /** A programme playing from the channel's archive (catch-up). */
    data class CatchupPlay(val title: String?, val startMs: Long, val stopMs: Long)
    private val _catchup = MutableStateFlow<CatchupPlay?>(null)
    /** The archived programme playing, or null while watching live. */
    val catchup: StateFlow<CatchupPlay?> = _catchup
    private var catchupUserAgent: String? = null

    /** A film or episode is playing (Movies & Series); live channels are off meanwhile. */
    @Volatile private var vodActive = false
    /** Session-only subtitle sync override while playing VOD; null = use the global setting. */
    private var vodSubtitleOffsetMs: Int? = null
    /** Active VOD title reference (playlistId, titleKey) for persisting subtitle sync from tools. */
    @Volatile private var vodTitleRef: Pair<Long, String>? = null
    /** The film or episode reached its end. */
    val vodEnded = MutableStateFlow(false)

    val isVodActive: Boolean get() = vodActive
    val currentVodSubtitleOffsetMs: Int? get() = vodSubtitleOffsetMs
    val currentVodTitleRef: Pair<Long, String>? get() = vodTitleRef

    /** Sets a session-only subtitle sync for the VOD title playing (null = fall back to global setting). */
    fun setVodSubtitleOffset(offsetMs: Int?) {
        vodSubtitleOffsetMs = offsetMs
        syncSubtitleOffset()
    }

    /** While Subtitle sync is open: the value being tried, over the saved one until the dialog has saved it. */
    private var subtitleOffsetTrial: Int? = null

    fun trySubtitleOffset(offsetMs: Int?) {
        subtitleOffsetTrial = offsetMs
        syncSubtitleOffset()
    }

    private fun syncSubtitleOffset() {
        val offsetMs = subtitleOffsetTrial ?: if (vodActive) {
            vodSubtitleOffsetMs ?: settings.subtitleOffsetMs
        } else {
            val key = _current.value?.let { "${it.playlistId}:${it.stableKey}" }
            settings.subtitleOffsetFor(key)
        }
        val limit = app.tiviate.ui.player.SUBTITLE_SYNC_LIMIT_MS
        engineOrNull?.setSubtitleOffsetMs(offsetMs.coerceIn(-limit, limit))
    }

    /** Plays a film or episode from [startAtMs]; the live channel stops (it comes back on the live screens). */
    fun playVod(
        url: String,
        key: String,
        startAtMs: Long,
        userAgent: String?,
        subtitle: ExternalSubtitle? = null,
        subtitleOffsetMs: Int? = null,
        titleRef: Pair<Long, String>? = null,
    ) {
        if (!foreground) return
        rowJob?.cancel()
        historyJob?.cancel()
        _current.value = null
        _catchup.value = null
        engineOrNull?.archiveSpan = null
        _playingFrom.value = null
        vodActive = true
        vodTitleRef = titleRef
        vodSubtitleOffsetMs = subtitleOffsetMs
        syncSubtitleOffset()
        vodEnded.value = false
        engine.play(url, emptyMap(), userAgent ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent, "$VOD_KEY$key", startAtMs, subtitle = subtitle)
    }

    /** Leaves a film or episode: the player stops, so the live screens start the channel again. */
    fun stopVod() {
        if (!vodActive) return
        vodActive = false
        vodTitleRef = null
        vodSubtitleOffsetMs = null
        syncSubtitleOffset()
        engineOrNull?.stop()
    }

    /** The parental PIN was entered: locked channels play until the app leaves the screen (or "Stay unlocked" runs out). */
    val unlocked = MutableStateFlow(false)
    /** When a timed unlock ("Stay unlocked") ends; 0 = none. */
    var unlockedUntil = 0L
        private set

    fun unlock() {
        unlockedUntil = if (settings.unlockMinutes > 0) System.currentTimeMillis() + settings.unlockMinutes * 60_000L else 0L
        unlocked.value = true
    }
    /** A locked channel is waiting for the PIN; runs once the PIN is right. */
    val pinRequest = MutableStateFlow<(() -> Unit)?>(null)
    /** [pinRequest] is for switching to a locked playlist (the PIN pad says so), not a channel. */
    var pinForPlaylist = false
        private set

    /** True when [channel] needs the PIN first (the request is then shown and replayed after it). */
    private fun needsPin(channel: ChannelEntity, retry: () -> Unit): Boolean {
        if (unlocked.value || !app.tiviate.data.Parental.locked(settings, channel)) return false
        pinForPlaylist = false
        pinRequest.value = retry
        return true
    }

    /** True when switching to [playlistId] needs the PIN first (Lock with the PIN); [retry] runs once it is right. */
    fun needsPlaylistPin(playlistId: Long, retry: () -> Unit): Boolean {
        if (unlocked.value || !app.tiviate.data.Parental.playlistLocked(settings, playlistId)) return false
        pinForPlaylist = true
        pinRequest.value = retry
        return true
    }

    /** Sleep timer: app-wide, so it keeps counting in the guide too. */
    val sleep = SleepTimer()
    private val _sleepMinutes = MutableStateFlow<Int?>(null)
    /** Minutes left (null = off), refreshed while the timer runs. */
    val sleepMinutes: StateFlow<Int?> = _sleepMinutes
    private val _sleepDue = MutableStateFlow(false)
    /** True once the timer fired: playback is stopped and the app should close. */
    val sleepDue: StateFlow<Boolean> = _sleepDue
    private var sleepJob: Job? = null
    private var rowJob: Job? = null

    /** What plays now, without creating the player (background work: a worker mustn't start ExoPlayer for a look). */
    val playingKey: String? get() = engineOrNull?.state?.value?.channelKey

    /**
     * Created on first use so app start doesn't pay for codec/player setup. ExoPlayer must be
     * created on the main thread, so creation is always marshalled there.
     */
    val engine: Media3Engine
        get() {
            engineOrNull?.let { return it }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return Media3Engine(context, http, settings).also {
                    engineOrNull = it
                    it.onEnded = ::archiveEnded
                    it.onGiveUp = ::failover
                    it.onArchiveIgnored = ::archiveIgnored
                    it.onNotice = { text -> notices.tryEmit(text) }
                    syncSubtitleOffset()
                    if (it.restartedTwice()) softwareAfterRestarts()
                }
            }
            val created = java.util.concurrent.CompletableFuture<Media3Engine>()
            Handler(Looper.getMainLooper()).post { created.complete(engine) }
            return created.get()
        }

    private fun softwareAfterRestarts() {
        scope.launch { settingsStore.update { it.copy(preferSoftwareDecoder = true) } }
        android.widget.Toast.makeText(context, app.tiviate.ui.t("This device restarted twice while changing channels. The software video decoder is now on.") + " (${app.tiviate.ui.t("Settings")} → ${app.tiviate.ui.t("Playback")})", android.widget.Toast.LENGTH_LONG).show()
    }

    init {
        scope.launch {
            settingsStore.settings.collect { s ->
                settings = s
                engineOrNull?.reconfigure(s)
                syncSubtitleOffset()
            }
        }
    }

    /**
     * False while the app is off screen (Home, TV standby). A zap, number entry or list autoplay that was
     * still pending then must not start a stream behind the TV's home screen (and hold the connection).
     */
    @Volatile var foreground = true

    /** Tunes [channel]. Re-tuning the channel that is already playing is a no-op (no reconnect). */
    fun tune(channel: ChannelEntity, playlistUserAgent: String?) {
        if (!foreground) return
        lastUserAgent = playlistUserAgent
        if (needsPin(channel) { tune(channel, playlistUserAgent) }) return
        val already = _current.value?.stableKey == channel.stableKey && _current.value?.playlistId == channel.playlistId
        if (already && engine.state.value.error == null && (engine.state.value.channelKey == channel.stableKey || _playingFrom.value != null)) return
        if (!already) look = null // picked in the playlist looked into: it stays
        _current.value?.takeIf { it.stableKey != channel.stableKey }?.let { _previous.value = it }
        _current.value = channel
        _catchup.value = null
        engineOrNull?.archiveSpan = null
        vodActive = false
        vodTitleRef = null
        vodSubtitleOffsetMs = null
        syncSubtitleOffset()
        resetChain()
        if (!servers.containsKey(channel.playlistId)) scope.launch {
            channels.playlist(channel.playlistId)?.let { p -> servers[p.id] = p.xtreamServer.orEmpty() to p.xtreamBackupServers.orEmpty() }
        }
        val copy = movedTo[channel.id]?.takeIf { settings.failoverToOtherPlaylists && allowed(it.channel) }
        if (copy != null) playCopy(copy) else playOwn(channel, playlistUserAgent)
        scope.launch { settingsStore.update { it.copy(lastChannelKey = channel.stableKey, lastChannelPlaylistId = channel.playlistId) } }
        trackHistory(channel)
        followRow(channel)
    }

    /** Another playlist is shown while the channel plays on (GitHub #242): the one before, its group, and the one [at] now. */
    private class Look(val from: Long?, val group: String?, val at: Long)
    private var look: Look? = null
    val lookingElsewhere: Boolean get() = look != null

    /**
     * Shows playlist [id] in the lists; the channel plays on until one is picked there. False when nothing plays.
     * With [andBack], leaving the lists without picking one brings the playlist before back ([lookOver]).
     */
    suspend fun lookInto(id: Long, andBack: Boolean): Boolean {
        if (_current.value == null || playingKey == null) return false
        val s = settingsStore.settings.first()
        val before = look?.takeIf { it.at == s.activePlaylistId } ?: Look(s.activePlaylistId, s.lastGroup, id)
        val home = id == before.from
        look = Look(before.from, before.group, id).takeIf { andBack && !home }
        settingsStore.update { it.copy(activePlaylistId = id, lastGroup = if (home) before.group else null) }
        return true
    }

    /** At the video again: no channel was picked in the playlist looked into, so the one before is the active one again. */
    suspend fun lookOver() {
        val l = look ?: return
        look = null
        val from = l.from ?: return
        if (_current.value == null || channels.playlist(from) == null) return
        settingsStore.update { if (it.activePlaylistId == l.at) it.copy(activePlaylistId = from, lastGroup = l.group) else it }
    }

    private fun playOwn(channel: ChannelEntity, playlistUserAgent: String?) {
        _playingFrom.value = null
        markTried(channel.streamUrl)
        engine.play(
            channel.streamUrl, headers(channel), userAgent(channel, playlistUserAgent), channel.stableKey,
            drm = DrmSupport.of(channel), manifestMime = DrmSupport.mime(channel.manifestType),
        )
    }

    /** Its own engine key: stable keys repeat across playlists, and the viewer's row must never rewrite the copy's link. */
    private fun playCopy(copy: PlaylistChannel) {
        val own = _current.value ?: return
        val c = copy.channel
        movedTo[own.id] = copy
        _playingFrom.value = copy
        markTried(c.streamUrl)
        copies++
        engine.play(
            c.streamUrl, headers(c), userAgent(c, copy.playlist.userAgent), "${c.playlistId}:${c.stableKey}",
            drm = DrmSupport.of(c), manifestMime = DrmSupport.mime(c.manifestType), quick = true,
        )
    }

    /** [own] from one of its provider's backup addresses ([url]): still the channel's own stream, on another server. */
    private fun playBackup(own: ChannelEntity, url: String) {
        _playingFrom.value = null
        markTried(url)
        app.tiviate.data.EventLog.note("Player", "Trying the playlist's backup address ${runCatching { java.net.URI(url).host }.getOrNull()}")
        engine.play(url, headers(own), userAgent(own, lastUserAgent), own.stableKey, drm = DrmSupport.of(own), manifestMime = DrmSupport.mime(own.manifestType), quick = true)
    }

    /** Plays one of the channel's sources the viewer picked by hand: the picked link stays until the next tune. */
    fun playSource(source: PlaylistChannel) {
        val own = _current.value ?: return
        if (vodActive || _catchup.value != null) return
        resetChain()
        if (source.channel.id == own.id) playOwn(own, lastUserAgent) else playCopy(source)
    }

    private fun markTried(url: String) {
        tried += url
        StreamFallback.otherFormat(url)?.let { tried += it }
    }

    private fun resetChain() {
        tried.clear()
        attempts.clear()
        ownIssue = null
        copies = 0
    }

    internal fun allowed(c: ChannelEntity) = unlocked.value || !app.tiviate.data.Parental.locked(settings, c)

    /**
     * The engine gave up on the live channel: the same channel from another playlist plays, or the own link once
     * more after a remembered copy, or else the error card says what was tried. False = the error card as before.
     */
    private fun failover(issue: PlaybackIssue, detail: String?): Boolean {
        val own = _current.value ?: return false
        if (vodActive || _catchup.value != null) return false
        val from = _playingFrom.value
        // The provider's backup addresses first: the same link on another of its servers.
        val backup = if (from != null) null else servers[own.playlistId]?.let { (server, backups) ->
            app.tiviate.core.xtream.XtreamServers.onBackups(own.streamUrl, server.ifEmpty { null }, app.tiviate.core.xtream.XtreamServers.parse(backups))
        }?.firstOrNull { it !in tried }
        if (backup == null && !settings.failoverToOtherPlaylists) { freshLink(own, issue); return false }
        if (from == null) ownIssue = issue
        attempts += listOfNotNull(from?.playlist?.name, detail).joinToString(": ")
        val started = engine.startCount
        val others = settings.failoverToOtherPlaylists
        scope.launch {
            val sibling = if (others && (settings.repeatsAsSources || settings.qualityCopiesAsOne) && settings.failoverWithinPlaylist) runCatching { channels.siblingSources(own) }.getOrDefault(emptyList())
                .firstOrNull { it.channel.streamUrl !in tried && allowed(it.channel) } else null
            val next = if (!others) null else runCatching { channels.elsewhere(own) }.getOrDefault(emptyList())
                .firstOrNull { it.channel.streamUrl !in tried && allowed(it.channel) }?.takeIf { copies < MAX_COPIES }
            val e = engineOrNull ?: return@launch
            if (e.startCount != started || e.state.value.channelKey == null) return@launch // a tune, retry or stop came first
            when {
                backup != null -> playBackup(own, backup)
                sibling != null -> playCopy(sibling)
                next != null -> playCopy(next)
                own.streamUrl !in tried -> { movedTo.remove(own.id); playOwn(own, lastUserAgent) } // came straight to a copy: the own link once more
                else -> {
                    movedTo.remove(own.id)
                    _playingFrom.value = null
                    e.showIssue(ownIssue ?: issue, attempts.filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null })
                    freshLink(own, ownIssue ?: issue)
                }
            }
        }
        return true
    }

    /**
     * GitHub #240 (trmdi): in lists whose links expire, a channel that won't start only has an old link. Behind the error
     * card the list loads again, and the channel starts by itself when its link is another one now.
     */
    private fun freshLink(own: ChannelEntity, issue: PlaybackIssue) {
        if (issue != PlaybackIssue.CHANNEL_UNAVAILABLE && issue != PlaybackIssue.ACCESS_DENIED) return
        scope.launch {
            if (!reloadList(own.playlistId)) return@launch
            val fresh = channels.byKey(own.playlistId, own.stableKey)?.takeIf { it.streamUrl != own.streamUrl } ?: return@launch
            val now = _current.value
            if (now?.stableKey != own.stableKey || now.playlistId != own.playlistId || vodActive || _catchup.value != null) return@launch
            if (engineOrNull?.state?.value?.issue == null) return@launch // it plays, or is being tried, already
            app.tiviate.data.EventLog.note("Player", "The playlist has a new link for this channel: starting it")
            tune(fresh, lastUserAgent)
        }
    }

    /** "Try again" on the error card: starts over from the channel's own link; other playlists follow if it fails again. */
    fun retry() {
        val own = _current.value
        if (own == null || vodActive || _catchup.value != null) return engine.retryNow()
        resetChain()
        movedTo.remove(own.id)
        if (engine.state.value.channelKey == own.stableKey) {
            _playingFrom.value = null
            markTried(own.streamUrl)
            engine.retryNow()
        } else {
            playOwn(own, lastUserAgent)
        }
    }

    private fun headers(channel: ChannelEntity) = channel.requestHeaders()

    private fun userAgent(channel: ChannelEntity, playlistUserAgent: String?) =
        channel.userAgent ?: playlistUserAgent ?: app.tiviate.data.stalker.StalkerLinks.userAgent(channel.streamUrl) ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent

    /**
     * Plays a programme from the channel's archive: one that already aired, or the one on air from its start (discussion
     * #184). False when the channel has no archive for it (the caller then plays the channel live).
     */
    fun playCatchup(channel: ChannelEntity, playlist: PlaylistEntity?, title: String?, startMs: Long, stopMs: Long): Boolean {
        if (!foreground) return false
        val now = System.currentTimeMillis()
        val type = Catchup.effectiveType(channel.catchupType, channel.catchupSource, settings.catchupGuess)
        val onAir = Catchup.fromStart(type, channel.catchupSource, channel.catchupDays, startMs, stopMs, now)
        if (!onAir && !Catchup.available(type, channel.catchupSource, channel.catchupDays, startMs, stopMs, now)) return false
        if (needsPin(channel) { playCatchup(channel, playlist, title, startMs, stopMs) }) return true
        // java.util time zones: Android 7 boxes have no java.time (GitHub #55: archive playback closed Tiviate there).
        val serverZone = Catchup.zone(playlist?.serverTimezone)
        val urls = Catchup.urls(type, channel.catchupSource, channel.streamUrl, startMs, stopMs, now, serverZone ?: Catchup.UTC, local = serverZone ?: java.util.TimeZone.getDefault())
            .ifEmpty { return false }
        app.tiviate.data.EventLog.note(
            "Archive", "${channel.name}: type ${type ?: "none"}, ${(stopMs - startMs) / 60_000} min, ${(now - startMs) / 60_000} min ago${if (onAir) ", on air" else ""}; " +
                urls.joinToString { app.tiviate.data.Logs.archiveForm(it) },
        )
        _current.value?.takeIf { it.stableKey != channel.stableKey }?.let { _previous.value = it }
        _current.value = channel
        _catchup.value = CatchupPlay(title, startMs, stopMs)
        // The bar measures the programme the guide announced, not the window the provider served.
        engine.archiveSpan = startMs to stopMs
        engine.archiveToNow = onAir
        engine.archiveLive = channel.streamUrl
        engine.archiveFrom = { from ->
            Catchup.urls(type, channel.catchupSource, channel.streamUrl, from, stopMs, System.currentTimeMillis(), serverZone ?: Catchup.UTC, local = serverZone ?: java.util.TimeZone.getDefault())
        }
        _playingFrom.value = null
        look = null
        vodActive = false
        vodTitleRef = null
        vodSubtitleOffsetMs = null
        syncSubtitleOffset()
        catchupUserAgent = playlist?.userAgent
        engine.play(
            urls.first(), headers(channel), userAgent(channel, playlist?.userAgent), "${channel.stableKey}@$startMs",
            // GitHub #244: an archive link rarely shows that it is DASH; the playlist says so for the channel.
            drm = DrmSupport.of(channel), manifestMime = StreamType.mimeFromUrl(urls.first()) ?: DrmSupport.mime(channel.manifestType), alternatives = urls.drop(1),
        )
        followRow(channel)
        return true
    }

    /** #105 (Denio-7): saves the archived programme playing, with the link that plays it; false when no archive plays. */
    fun recordArchive(): Boolean {
        val play = _catchup.value ?: return false
        val channel = _current.value ?: return false
        val link = engine.archiveLinkFromStart() ?: return false
        scope.launch { app.tiviate.data.record.Recordings.recordArchive(context, channel, play.title ?: channel.name, play.startMs, play.stopMs, link) }
        return true
    }

    /** Short messages for the viewer (English, translated where shown). */
    val notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** The server sent live TV for every archive link (GitHub #31): the channel plays live, and the viewer is told why. */
    private fun archiveIgnored() {
        val channel = _current.value ?: return
        if (_catchup.value == null) return
        notices.tryEmit("No archive for this programme: the channel's server sent live TV")
        Handler(Looper.getMainLooper()).post { tune(channel, catchupUserAgent) }
    }

    /** An archived programme reached its end: carry on with the channel live. */
    private fun archiveEnded(): Boolean {
        if (vodActive) { vodEnded.value = true; return true }
        val channel = _current.value ?: return false
        if (_catchup.value == null) return false
        Handler(Looper.getMainLooper()).post { tune(channel, catchupUserAgent) }
        return true
    }

    /** Keeps [current] in step with the database: a resync or guide link updates the playing channel. */
    private fun followRow(channel: ChannelEntity) {
        rowJob?.cancel()
        rowJob = scope.launch {
            channels.observe(channel.playlistId, channel.stableKey).filterNotNull().collect { row ->
                if (_current.value?.stableKey != row.stableKey) return@collect
                _current.value = row
                engineOrNull?.updateUrl(row.stableKey, row.streamUrl)
            }
        }
    }

    /** Starts the sleep timer for [minutes], or turns it off when null. */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        if (minutes == null) {
            sleep.cancel()
            _sleepMinutes.value = null
            return
        }
        sleep.start(minutes)
        _sleepMinutes.value = sleep.minutesLeft()
        sleepJob = scope.launch {
            while (isActive) {
                delay(15_000)
                _sleepMinutes.value = sleep.minutesLeft()
                if (sleep.isDue()) {
                    sleep.cancel()
                    _sleepMinutes.value = null
                    stop()
                    _sleepDue.value = true
                    break
                }
            }
        }
    }

    fun consumeSleepDue() {
        _sleepDue.value = false
    }

    /** The app left the screen: playback stops, and so does the sleep timer (it would close the app next time). */
    /** [resumeLater]: false when the viewer stopped it (Stop in the background-playback notification). */
    fun onAppHidden(resumeLater: Boolean = true) {
        foreground = false
        if (System.currentTimeMillis() >= unlockedUntil) unlocked.value = false // locked channels ask again next time (unless "Stay unlocked" still runs)
        pinRequest.value = null
        setSleepTimer(null)
        consumeSleepDue()
        movedTo.clear() // the channel's own link gets its chance again next time
        // GitHub #86: the live channel playing (or still loading) comes back with the app, not "Tap a channel".
        hiddenWhile = _current.value?.takeIf { resumeLater && !vodActive && _catchup.value == null }?.let { it to lastUserAgent }
        stop()
    }

    /** The live channel the app was playing when it left the screen, with its playlist's User-Agent. */
    private var hiddenWhile: Pair<ChannelEntity, String?>? = null

    /** Back on screen: the channel [onAppHidden] stopped plays again; false when there was none. */
    fun resumeAfterHidden(): Boolean {
        val (channel, userAgent) = hiddenWhile ?: return false
        hiddenWhile = null
        if (_current.value == null) tune(channel, userAgent)
        return true
    }

    /** Nothing comes back with the app: another player took over the channel. */
    fun forgetHidden() { hiddenWhile = null }

    /** The live channel stopped by [pauseForScreen], with its playlist's User-Agent. */
    private var stoppedForScreen: Pair<ChannelEntity, String?>? = null
    private var lastUserAgent: String? = null

    /** A screen without the video opened (Settings, Movies & Series…): live TV stops instead of playing on behind it. */
    fun pauseForScreen() {
        val channel = _current.value ?: return
        if (vodActive || _catchup.value != null || engineOrNull?.state?.value?.channelKey == null) return
        stoppedForScreen = channel to lastUserAgent
        stop()
    }

    /** Back on a screen with the video: the channel [pauseForScreen] stopped plays again, live. */
    fun resumeAfterScreen() {
        val (channel, userAgent) = stoppedForScreen ?: return
        stoppedForScreen = null
        if (_current.value == null) tune(channel, userAgent)
    }

    fun stop() {
        historyJob?.cancel()
        rowJob?.cancel()
        engineOrNull?.stop()
        _current.value = null
        _catchup.value = null
        engineOrNull?.archiveSpan = null
        _playingFrom.value = null
    }

    fun release() {
        stop()
        engineOrNull?.release()
        engineOrNull = null
    }

    /** Recent records a channel after the chosen delay (5 s by default), then adds watch time every minute. */
    private fun trackHistory(channel: ChannelEntity) {
        historyJob?.cancel()
        historyJob = scope.launch {
            val delaySec = settings.recentDelaySec.coerceIn(1, 120)
            delay(delaySec * 1_000L)
            channels.recordWatch(channel.playlistId, channel.stableKey, delaySec, keep = settings.recentCount)
            var noted: Long? = null // start of the programme last put in the programme history
            while (isActive) {
                delay(60_000)
                channels.recordWatch(channel.playlistId, channel.stableKey, 60, keep = settings.recentCount)
                // A minute or more of a programme: it goes into "Programmes you watched".
                val ref = channel.epgRef ?: continue
                val now = channels.nowNext(listOf(ref))[ref]?.now ?: continue
                if (!settings.programmeHistoryOn || now.startMs == noted) continue
                noted = now.startMs
                val watched = app.tiviate.data.WatchedProgramme(now.startMs, now.stopMs, channel.playlistId, channel.stableKey, channel.name, now.title)
                settingsStore.update { it.copy(programmeHistory = app.tiviate.data.rememberProgramme(it.programmeHistory, watched)) }
            }
        }
    }

    suspend fun currentSettings(): AppSettings = settingsStore.settings.first()

    companion object {
        /** Other playlists tried per tune, at most. */
        private const val MAX_COPIES = 3
    }
}

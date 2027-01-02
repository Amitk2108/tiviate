package app.tiviate.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import app.tiviate.data.AppSettings
import app.tiviate.data.StereoUpmixMode
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient

/**
 * Media3 ExoPlayer tuned for live IPTV on TV boxes: hardware decoding with fallback, fast start,
 * live speed pinned at 1.0×, automatic reconnect with backoff and a stall watchdog.
 * Must be used from the main thread.
 */
@OptIn(UnstableApi::class)
class Media3Engine(
    private val context: Context,
    private val http: OkHttpClient,
    private var settings: AppSettings,

    private val watchdog: StallWatchdog = StallWatchdog(),
) : PlaybackEngine {

    private data class Request(
        val url: String,
        val headers: Map<String, String>,
        val userAgent: String,
        val channelKey: String,
        val forcedMime: String? = null,
        /** The other format (.ts <-> .m3u8) was already tried for this channel. */
        val triedOtherFormat: Boolean = false,
        /** The channel's own link from the playlist (url may be the other format, after a fallback). */
        val originalUrl: String = url,
        /** The stream has played at least once: later errors reconnect to the same link, no format guessing. */
        val played: Boolean = false,
        /** Asked once more without "ExoPlayerLib" in the User-Agent (GitHub #174). */
        val plainAgent: Boolean = false,
        /** Decided when it first plays: a film (fixed length), not live. A live list that later ends stays live. */
        val film: Boolean = false,
        /** An archive link was checked once its window was known (did the server ignore the archive query?). */
        val archiveChecked: Boolean = false,
        /** Resume point of a film, used for the first connection only. */
        val startAtMs: Long = 0,
        val drm: DrmSpec? = null,
        /** The stream type the playlist states (e.g. DASH for a link without ".mpd"). */
        val manifestMime: String? = null,
        /** Links still to try while nothing has played yet. */
        val alternatives: List<String> = emptyList(),
        val subtitle: ExternalSubtitle? = null,
    )

    /** Channels that only played in the other format: later tunes go straight to it (this run of the app). */
    private val workingUrl = HashMap<String, String>()

    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state

    private var request: Request? = null

    /** Sound against picture, µs (+ = sound later); read by the audio sink on the playback thread. */
    @Volatile private var audioOffsetUs: Long = settings.audioOffsetMs * 1_000L
    /** Subtitles against picture, µs (+ = subtitles later); read by the subtitle stream wrapper on the playback thread. */
    @Volatile private var subtitleOffsetUs: Long = settings.subtitleOffsetMs * 1_000L
    @Volatile private var rearSpeakerPercent = settings.rearSpeakerPercent
    private var surroundChecked = false
    private var subtitlesChecked = false
    /** The channel's tracks as last written to the log: each change once (a report shows what played). */
    private var tracksNoted: String? = null
    /** kaczi99's FHD RAW channels started, then stopped, and the reports couldn't say why: the decoders and sound path a channel
     *  used, and its first wait for data after it started, are written once per channel. */
    private val decodersNoted = mutableSetOf<String>()
    /**
     * Video decoders that gave a channel's pictures out of order (GitHub #170): that channel gets the next one, for this run
     * of the app. By channel: kept for all of them, one such channel took the device's decoder from every other until
     * Tiviate was started again (discussion #224).
     */
    private val avoidedDecoders = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    /** Those of the channel the player is built for. Before the player: buildPlayer()'s choice of decoder reads it. */
    @Volatile private var avoidedNow: Set<String> = emptySet()
    /** TS and HLS channels whose interlaced pictures go to the decoder with both fields in one input (WholePictures.kt), for this run. */
    private val fieldsTogether = mutableSetOf<String>()
    @Volatile private var videoDecoderName: String? = null
    @Volatile private var audioDecoderName: String? = null
    private var stillHereAtMs = 0L
    /** A Pluto TV session of this playback's own (see [withOwnPlutoSession]). */
    @Volatile private var plutoSid = java.util.UUID.randomUUID().toString()
    private val outOfOrder = OutOfOrderWatch()
    /**
     * Discussion #208 (report 759, Amlogic): a channel that went from whole pictures to two fields and back every few
     * seconds, and two or three pictures came far too late at each change: too few for [outOfOrder], yet it flickered.
     */
    private val mixedOrder = OutOfOrderWatch(limit = 3, windowUs = 30_000_000)
    /** Channels whose pictures are put in order after the decoder ([OrderedCodec]), and how many are kept back for it, for this run. */
    private val putInOrder = HashMap<String, Int>()
    /** For the channel playing now; read on the playback thread. */
    @Volatile private var keptForOrder = 0
    /** Channels that jerked with their pictures put in order: never again in this run. */
    private val jerkedInOrder = mutableSetOf<String>()
    /** Channels too far out of order to be put in order that had a fresh decoder of the same kind, and when, for this run. */
    private val freshForOrder = HashMap<String, Long>()
    /**
     * A decoder handed on from the channel before gave no picture on this device: each channel gets its own from now on.
     * shortcut: for this run of the app; keep it on the device if reports show the first wait at every start.
     */
    @androidx.annotation.VisibleForTesting
    @Volatile internal var decoderEachChannel = false
    /**
     * Reports 642, 649, 654, 680, 694, 695 and 709 (Android 14, c2.amlogic): a decoder kept from the channel before broke in up
     * to one of three changes to a picture of another size ("Error 0x80000000"), hardly ever with the same size or a new
     * decoder. Amlogic and Nvidia get a new one from the start ([needsNewDecoderForSize]); any other device learns this from its
     * first failure, and keeps it.
     */
    private val decoderPrefs get() = context.getSharedPreferences("decoders", Context.MODE_PRIVATE)
    @androidx.annotation.VisibleForTesting
    @Volatile internal var newDecoderForSize = decoderPrefs.getBoolean("new_for_size", false)
    /**
     * Reports 657 and 667 (Fire TV, MediaTek): given the two fields of an interlaced picture one by one, the decoder makes two
     * pictures of each, 100 a second, and falls behind. Learned once a channel that jerked played well with its fields together.
     */
    @Volatile private var joinAllFields = decoderPrefs.getBoolean("join_fields", false)
    /** The channel playing now goes on with the decoder of the one before. */
    private var videoDecoderKept = false
    /** What a channel whose picture jerked was started again with: learned for the others once it plays well ([jerkCured]). */
    private class JerkCure(val key: String, val newDecoder: Boolean, val fields: Boolean)
    private var jerkCure: JerkCure? = null
    /** Channels started again for it once in this run: a box too slow for a channel isn't helped by a second time. */
    private val jerkTried = mutableSetOf<String>()
    /** The channel playing now was given the last one's decoder although its picture has another size. */
    @Volatile private var keptOverSize = false
    /** What the video decoder had taken, and since when no more ([noPictureOutput]). */
    private var takenBefore = 0
    private var takenSinceMs = 0L
    private val answers = AnswerWatch()
    /** The stream playing now is HLS or DASH (see [stuckLimitMs]). */
    private var inPieces = false
    private val restartGuard = RestartGuard(java.io.File(context.filesDir, "channel-change")) { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0) }
    /** Channels on which the playback thread hung once. */
    private val hungChannels = mutableSetOf<String>()
    private val bitrate = BitrateMeter()
    private var playedMs = 0L
    private var lastTickMs = 0L
    private var noStillNoted = false
    private var stallNoted = false
    private var droppedFrames = 0
    private var playingSinceMs = 0L
    /** Rewind live TV (Settings → Playback): the buffer on the device, and which link it holds (or couldn't). */
    private var liveBuffer: LiveBuffer? = null
    private var bufferedLink: String? = null
    private var bufferedLocal: String? = null
    private var unbufferable: String? = null
    /** The rewind buffer is taking a channel in (it holds a connection to the provider). */
    internal val rewindBufferAlive: Boolean get() = liveBuffer?.alive == true
    /** An HLS link that listed no sound: started again reading the stream itself instead of trusting its playlist. */
    private var hlsReadStream: String? = null
    /** Reports 278, 279, 330: the source playing reads an HLS list as one TS stream ([HlsAsTsDataSource]); and the channels that failed so. */
    private var allAudioPath = false
    // Report 409: kept by channel, not link: a link with a new token each tune was tried (and waited for) every time.
    /**
     * Channels whose "every sound track" reading failed: the usual HLS player at once. Kept for a week across restarts
     * (reports 427, 479: each start of the app spent 5 s failing on the same channel first).
     */
    private val allAudioPrefs by lazy { context.getSharedPreferences("hls_all_audio", android.content.Context.MODE_PRIVATE) }
    private val allAudioFailed: MutableSet<String> by lazy {
        val weekAgo = System.currentTimeMillis() - 7 * 86_400_000L
        allAudioPrefs.getStringSet("failed", emptySet()).orEmpty()
            .mapNotNull { e -> e.substringBefore('|').toLongOrNull()?.takeIf { it > weekAgo }?.let { e.substringAfter('|') } }.toHashSet()
    }

    private fun rememberAllAudioFailed(channelKey: String) {
        allAudioFailed += channelKey
        val now = System.currentTimeMillis()
        val weekAgo = now - 7 * 86_400_000L
        val kept = allAudioPrefs.getStringSet("failed", emptySet()).orEmpty()
            .filter { e -> e.substringBefore('|').toLongOrNull()?.let { it > weekAgo } == true && e.substringAfter('|') != channelKey }
            .takeLast(500)
        allAudioPrefs.edit().putStringSet("failed", (kept + "$now|$channelKey").toSet()).apply()
    }
    private val bufferScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    /** Reddit (Mi Box S): MPEG-TS streams don't state their frame rate, so "Match refresh rate" measures it. */
    private val frameRateMeter = FrameRateMeter()
    private val tunnelledRate = FrameCountRate()

    /** "Select surround audio track by default": once per channel, switch to a 5.1/7.1 track if there is one. */
    private fun preferSurround(tracks: Tracks) {
        val groups = tracks.groups
        if (groups.none { it.type == C.TRACK_TYPE_AUDIO }) return
        surroundChecked = true
        val current = tracks.selectedFormat(C.TRACK_TYPE_AUDIO)
        if ((current?.channelCount ?: 0) >= 6) return
        for (group in groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val f = group.getTrackFormat(i)
                if (group.isTrackSupported(i) && f.channelCount >= 6 && (current?.language == null || f.language == current.language)) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i)).build()
                    return
                }
            }
        }
    }

    /** English channels: once per channel, show an English (or unlabelled) subtitle track if the stream has one. */
    private fun englishChannelSubtitles(tracks: Tracks) {
        val audio = tracks.selectedFormat(C.TRACK_TYPE_AUDIO) ?: return
        // Closed captions are injected into every TS stream (see EXTRACTORS) and only shown when chosen:
        // while they are the only text tracks, the stream's own subtitles may still be on their way, so decide again.
        val texts = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) && !isClosedCaptions(g.getTrackFormat(it)) }.map { g to it } }
        if (texts.isEmpty() && tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) return
        subtitlesChecked = true
        if (!autoSubtitles(audio.language, settings.englishSubtitles, settings.subtitlesForAll)) return
        val pick = pickSubtitle(texts.map { (g, i) -> g.getTrackFormat(i).language }) ?: return
        val (group, index) = texts[pick]
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index)).build()
    }

    /** Called when a stream ends; returning true means the caller takes over (no reconnect). */
    var onEnded: (() -> Boolean)? = null

    /** The stream failed for good; true = the caller takes over and calls [showIssue] if nothing else plays. */
    var onGiveUp: ((PlaybackIssue, String?) -> Boolean)? = null

    /** The caller is finding another link: the spinner stays although the player is idle. */
    private var handingOver = false

    /** The link the next (re)connection will use. */
    val currentUrl: String? get() = request?.url

    /** How many times a stream connection was (re)opened; lets tests prove the guide never re-tunes. */
    var startCount: Int = 0
        private set
    private var pausedAtMs: Long? = null
    private var boundView: PlayerView? = null

    private val retryRunnable = Runnable { startCurrent(keepPlace = true) }
    private val reconnector: Reconnector = Reconnector(
        watchdog,
        schedule = { delay, issue ->
            _state.update { it.copy(isBuffering = true, retrying = reconnector.attempt, notice = if (issue.longRetry) BUSY_NOTICE else null) }
            main.postDelayed(retryRunnable, delay)
        },
        giveUp = { issue, detail -> gaveUp(issue, detail) },
    )

    internal fun gaveUp(issue: PlaybackIssue, detail: String?) {
        if (!mpvTried && settings.secondPlayer && secondPlayerHelps(issue) && secondPlayerFits() && startMpv("the usual player gave up: ${issue.name.lowercase()}")) return
        handingOver = true // set before stop(): its idle event must not hide the spinner
        player.stop() // a stalled stream still holds the account's connection
        dropBuffer() // and so does the rewind buffer; "Try again" takes the channel in afresh
        when {
            onGiveUp?.invoke(issue, detail) != true -> showIssue(issue, detail)
            handingOver -> _state.update { it.copy(isBuffering = true, retrying = 0, notice = null) } // not answered at once: still looking
        }
    }

    /** The error card for [issue]. */
    fun showIssue(issue: PlaybackIssue, detail: String?) {
        handingOver = false
        dropHeldPicture()
        _state.update {
            it.copy(isBuffering = false, isPlaying = false, issue = issue, issueDetail = detail, error = issue.title, notice = null, retrying = 0)
        }
    }

    /** Bytes the channel's own connections brought since the last tick; counted on the loading threads. */
    private val arrivedBytes = java.util.concurrent.atomic.AtomicLong()
    private val arrivals = object : androidx.media3.datasource.TransferListener {
        override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            arrivedBytes.addAndGet(bytesTransferred.toLong())
        }
        override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
    }

    private val emptyBuffer = EmptyBufferWatch()
    private var lastTickAtMs = 0L

    /** What an HLS channel's list looks like, for the log. */
    private fun listNote(p: ExoPlayer): String = (p.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.mediaPlaylist?.let { l ->
        "; list from ${l.mediaSequence}, ${l.segments.size} parts of ${l.durationUs / 1_000} ms in all, ${l.segments.lastOrNull()?.relativeDiscontinuitySequence ?: 0} breaks, " +
            "${l.segments.count { it.hasGapTag }} gaps, ${if (l.hasProgramDateTime) "with" else "without"} a clock"
    }.orEmpty()

    private val tick = object : Runnable {
        override fun run() {
            // Not elapsedRealtime: a device that slept has kept nobody waiting.
            if (request == null || mpvActive) answers.reset()
            else if (answers.onSample(SystemClock.uptimeMillis()) { answer -> android.os.Handler(player.playbackLooper).post { answer() } }) playerHung()
            val p = player
            val came = arrivedBytes.getAndSet(0)
            measureBitrate(p, came)
            if (SystemClock.elapsedRealtime() - requestedAtMs >= RestartGuard.STEADY_MS) restartGuard.steady()
            if (request != null && pausedAtMs == null && !mpvActive) {
                val buffering = p.playbackState == Player.STATE_BUFFERING
                // Logged: these restarts were silent, and a loop of them (report #234) left nothing to go on.
                val arriving = came > 0 && p.totalBufferedDuration < 5_000
                val loaded = p.totalBufferedDuration
                val given = listOfNotNull(p.videoDecoderCounters, p.audioDecoderCounters).sumOf { it.ensureUpdated(); it.queuedInputBufferCount }
                // Not "buffering": a player that believes in its buffer goes from waiting to playing and back many times a second (GitHub #238).
                val standing = p.currentPosition - lastTickAtMs in 0..499
                lastTickAtMs = p.currentPosition
                if (emptyBuffer.onSample(standing && request?.played == true && loaded >= settings.bufferPreset.restartMs + 2_000, given)) {
                    loadControl?.untrueMs = loaded
                    app.tiviate.data.EventLog.note("Player", "$loaded ms count as loaded and nothing of it reaches the decoders: loading goes on (${decoderCounts(p)}${listNote(p)})")
                }
                if (reconnector.onSample(SystemClock.elapsedRealtime(), p.isPlaying, buffering, p.currentPosition, arriving)) {
                    val r = request
                    if (r != null && leaveAllAudioPath(r, "stuck loading for ${watchdog.bufferingLimitMs / 1_000} s")) Unit
                    else if (r != null && archiveSpan != null && !r.played && r.alternatives.isNotEmpty()) {
                        // GitHub #105 (iLook): archive-…m3u8 answered with a list that then never loaded, and only that link was
                        // tried again; timeshift_rel-… worked. An archive link that never started gives way to the next form.
                        main.removeCallbacks(retryRunnable)
                        reconnector.reset()
                        val next = r.alternatives.first()
                        app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)} never started; next: ${app.tiviate.data.Logs.archiveForm(next)}")
                        _state.update { it.copy(retrying = 0, notice = null) }
                        request = r.copy(url = next, originalUrl = next, forcedMime = null, alternatives = r.alternatives.drop(1))
                        startCurrent()
                    } else {
                        app.tiviate.data.EventLog.note("Player", (if (buffering) "Stuck loading for ${watchdog.bufferingLimitMs / 1_000} s (retry ${reconnector.attempt}, ${p.totalBufferedDuration} ms buffered)" else "Picture stuck for 10 s (retry ${reconnector.attempt})") + "; " + decoderCounts(p))
                        if (buffering && p.totalBufferedDuration >= 5_000 && stuckWithData(p)) {
                            main.removeCallbacks(retryRunnable)
                            reconnector.reset()
                        }
                    }
                }
                // Discussion #184: the programme on air, from a list that goes on past its end (a timeshift): live at its end.
                if (archiveToNow && archiveGrowing && seekInfo()?.let { it.positionMs >= it.durationMs } == true) {
                    archiveToNow = false
                    onEnded?.invoke()
                }
                // A portal channel: the box's "still here" every 2 minutes while it plays, as a MAG box does; some portals end
                // the stream after a few minutes without it.
                val playing = request?.url
                if (playing != null && p.isPlaying && playing.startsWith(app.tiviate.data.stalker.StalkerLinks.SCHEME + "://") &&
                    SystemClock.elapsedRealtime() - stillHereAtMs >= 120_000
                ) {
                    stillHereAtMs = SystemClock.elapsedRealtime()
                    Thread { runCatching { app.tiviate.data.stalker.StalkerLinks.stillHere(playing) } }.start()
                }
                if (buffering && request?.played == false && SystemClock.elapsedRealtime() - requestedAtMs >= 3_000 && p.totalBufferedDuration >= 5_000) { noPictureInput(p); noPictureOutput() }
                if (buffering && request?.played == false && SystemClock.elapsedRealtime() - requestedAtMs >= 5_000) soundTooFarBehind(p)
                // Tunnelled video shows frames the app can't check for a frozen picture; a software decoder in use has nothing to fall back to.
                val video = p.videoFormat
                if (video != null && !softwareVideo && !settings.preferSoftwareDecoder && !settings.useTunneling) {
                    val c = p.videoDecoderCounters?.also { it.ensureUpdated() }
                    // Without a surface (another app on top) no picture can be shown.
                    val surface = (boundView?.videoSurfaceView as? android.view.SurfaceView)?.holder?.surface?.isValid != false
                    if (c != null && frozenPicture.onSample(
                            SystemClock.elapsedRealtime(), p.isPlaying && surface, c.renderedOutputBufferCount.toLong(), p.currentPosition,
                            leftOut = c.droppedBufferCount.toLong() + c.skippedOutputBufferCount,
                        )
                    ) {
                        val key = request?.channelKey
                        val what = "The picture stopped while the sound played (${video.sampleMimeType} ${video.width}×${video.height})"
                        // A new decoder didn't help, and it gives its pictures: they are behind the sound in the stream itself (675).
                        val behind = key != null && key in newDecoderChannels && picturesBeforeStart(c.queuedInputBufferCount, c.renderedOutputBufferCount, c.skippedOutputBufferCount)
                        val notDue = nextPictureNotDue(c.renderedOutputBufferCount, SentPictures.firstGapMs, SystemClock.elapsedRealtime() - playingSinceMs)
                        if (notDue) {
                            frozenPicture.reset()
                            if (notDueNoted.add(key.orEmpty())) app.tiviate.data.EventLog.note("Player", "The stream's second picture comes ${SentPictures.firstGapMs} ms after its first: waiting for it; ${decoderCounts(p)}")
                        } else if (behind) {
                            frozenPicture.reset()
                            if (behindSound.add(key.orEmpty())) app.tiviate.data.EventLog.note("Player", "$what: the stream's pictures are behind its sound, the decoder stays; ${decoderCounts(p)}")
                        // The software decoder was too slow here already: a new one of the device's again.
                        } else if (key != null && (newDecoderChannels.add(key) || softwareTooSlowFor(key))) {
                            // No report yet: the new decoder usually brings the picture back (505). A second freeze is one.
                            // Report 704 (Amlogic, Android 9): its fields came one by one, and it stopped after 40 to 50 s, twice.
                            val apart = fieldsApart(key, video) && SentPictures.fields
                            if (apart) fieldsTogether += key
                            app.tiviate.data.EventLog.note("Player", "$what: a new decoder for this channel${if (apart) ", and both fields of a picture go to it together" else ""}; ${decoderCounts(p)}")
                        } else {
                            softwareVideo = true
                            key?.let(softwareVideoChannels::add)
                            app.tiviate.data.EventLog.problem("Player", "$what: software video decoder for this channel. ${decoderCounts(p)}")
                        }
                        if (!behind && !notDue) {
                            surfaceHeld = true // the frozen decoder may not let go of it in time (report 652)
                            rebuildAndResume()
                        }
                    }
                }
                // Not while a film plays faster: pictures are left out on purpose then.
                if (video != null && !settings.useTunneling) p.videoDecoderCounters?.let { c ->
                    c.ensureUpdated()
                    jerkCure?.takeIf { it.key == request?.channelKey && c.renderedOutputBufferCount >= 500 && c.droppedBufferCount * 20 < c.renderedOutputBufferCount }?.let(::jerkCured)
                    if (jerking.onSample(SystemClock.elapsedRealtime(), p.isPlaying && p.playbackParameters.speed == 1f, c.renderedOutputBufferCount.toLong(), c.droppedBufferCount.toLong())) {
                        val at = SystemClock.elapsedRealtime() - requestedAtMs
                        val what = "The picture jerks (${video.sampleMimeType} ${video.width}×${video.height}). ${playedNote(p, at).orEmpty()}"
                        val key = request?.channelKey
                        when {
                            // Our own step to the software decoder made it worse: back to the device's.
                            softwareVideo && key != null -> {
                                noteSoftwareTooSlow(key, video)
                                softwareVideoChannels -= key
                                newDecoderChannels += key
                                softwareVideo = false
                                app.tiviate.data.EventLog.note("Player", "$what: the software video decoder is too slow, the device's own again for this channel")
                                rebuildAndResume()
                            }
                            // Report 706: the next decoder after one that lost the order was the software one, and the viewer had a
                            // quarter of the pictures for up to 25 minutes. The device's own plays far better, in order or not.
                            key != null && !settings.preferSoftwareDecoder && isSoftwareDecoder(videoDecoderName) && avoidedNow.any { !isSoftwareDecoder(it) } -> {
                                noteSoftwareTooSlow(key, video)
                                avoidedDecoders.remove(key)
                                avoidedNow = emptySet()
                                app.tiviate.data.EventLog.note("Player", "$what: the software video decoder is too slow, the device's own again for this channel")
                                rebuildAndResume()
                            }
                            settings.preferSoftwareDecoder && isSoftwareDecoder(videoDecoderName) ->
                                app.tiviate.data.EventLog.note("Player", "$what: \"Prefer software video decoder\" is on, and too slow for this channel")
                            // Reports 749, 762, 774, 805, 861 and 869: kept back to be put in order, most pictures came too late.
                            key != null && keptForOrder > 0 -> {
                                putInOrder.remove(key)
                                keptForOrder = 0
                                jerkedInOrder += key
                                jerking.reset() // still jerking: the next cure
                                app.tiviate.data.EventLog.note("Player", "$what: its pictures are no longer put in order")
                            }
                            // A decoder kept from the channel before can play in slow motion for as long as it lives (GitHub
                            // #224), and one given fields one by one can be too slow for them (657, 667).
                            key != null && (videoDecoderKept || fieldsApart(key, video)) && jerkTried.add(key) -> {
                                val cure = JerkCure(key, newDecoder = videoDecoderKept, fields = fieldsApart(key, video))
                                jerkCure = cure
                                if (cure.fields) fieldsTogether += key
                                app.tiviate.data.EventLog.note("Player", "$what: started again with a new decoder${if (cure.fields) ", and both fields of a picture go to it together" else ""}")
                                rebuildAndResume()
                            }
                            // Report 786: a file whose own times are wrong jerks on every device.
                            SentPictures.timesAreWrong || oneBadMoment(c.renderedOutputBufferCount, c.droppedBufferCount) -> {
                                jerking.reset()
                                app.tiviate.data.EventLog.note("Player", what)
                            }
                            else -> app.tiviate.data.EventLog.problem("Player", what)
                        }
                    }
                }
                // Tunnelled frames never reach frameRateMeter: count them instead, for "Match refresh rate".
                if (video != null && settings.useTunneling && settings.matchRefreshRate && video.frameRate <= 0 && _state.value.frameRate == null) {
                    val shown = p.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount.toLong() }
                    if (shown != null) tunnelledRate.onSample(SystemClock.elapsedRealtime(), p.isPlaying, shown)?.let { fps -> _state.update { it.copy(frameRate = fps) } }
                }
            }
            main.postDelayed(this, 1_000)
        }
    }

    private fun measureBitrate(p: ExoPlayer, came: Long) {
        val now = SystemClock.elapsedRealtime()
        if (p.isPlaying) playedMs += ((now - lastTickMs) * p.playbackParameters.speed).toLong()
        lastTickMs = now
        if (request?.played != true || mpvActive) return
        val kbps = bitrate.onSample(came, playedMs + p.totalBufferedDuration) ?: return
        if (kbps != _state.value.bitrateKbps) _state.update { it.copy(bitrateKbps = kbps) }
    }

    /** The playback thread doesn't answer (a decoder that never returned, report 507): the channel goes on with a new player. */
    private fun playerHung() {
        val key = request?.channelKey
        // The second time on this channel the device's decoder is left alone.
        val again = key != null && !hungChannels.add(key)
        if (again && !settings.useTunneling && !softwareTooSlowFor(key)) {
            softwareVideo = true
            softwareVideoChannels += key
        }
        val what = "The player stopped answering ($videoDecoderName, $audioDecoderName): a new one" + if (softwareVideo) " with the software video decoder" else ""
        // Once, the new player is the cure: only a second time on a channel is a report.
        if (again) app.tiviate.data.EventLog.problem("Player", what) else app.tiviate.data.EventLog.note("Player", what)
        main.removeCallbacks(retryRunnable)
        reconnector.reset()
        surfaceHeld = true
        rebuildAndResume()
    }

    /** The text subtitle lines as they change (null: none), for AI subtitles; set only while those are on. */
    @Volatile var onCueText: ((String?) -> Unit)? = null

    // ---- The last picture while the next channel loads ----
    // Reddit (Beneficial_Pool7643): the video's layer is told to keep its last picture, but many TVs clear it when the decoder
    // changes over or the picture gets another size, and every switch went through black. A still of it bridges that.
    private val held = kotlinx.coroutines.flow.MutableStateFlow<HeldPicture?>(null)
    override val heldPicture: kotlinx.coroutines.flow.StateFlow<HeldPicture?> get() = held
    /** Goes up with every still taken or let go: a copy that comes back late belongs to an earlier one. */
    private var holdNumber = 0
    /** A still is asked for or shown. */
    private var holding = false
    private val letGo = Runnable { dropHeldPicture() }

    /** Called before the player is touched: the copy is taken from what the layer shows now, and nothing waits for it. */
    private fun holdPicture() {
        // Zapping on before the channel in between showed anything: the still stays, there is no newer picture to take.
        if (holding && request?.played != true) {
            main.removeCallbacks(letGo)
            main.postDelayed(letGo, HELD_MS)
            return
        }
        dropHeldPicture()
        // "Black screen while switching channels" asks for black; a TextureView keeps its picture by itself; a tunnelled
        // or protected picture can't be copied; mpv draws on its own.
        if (settings.blackOnSwitch || settings.videoTextureView || settings.useTunneling || mpvActive) return
        val size = player.videoSize
        if (request?.let { it.played && it.drm == null } != true || size.width <= 0 || size.height <= 0) return
        val layer = (boundView?.videoSurfaceView as? android.view.SurfaceView)?.takeIf { it.holder.surface?.isValid == true } ?: return
        val width = minOf(HELD_WIDTH, size.width)
        val number = holdNumber
        runCatching {
            val still = android.graphics.Bitmap.createBitmap(width, (width.toLong() * size.height / size.width).toInt().coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
            android.view.PixelCopy.request(layer, still, { result ->
                if (result == android.view.PixelCopy.SUCCESS && number == holdNumber) held.value = HeldPicture(still, size.width, size.height)
                else if (result != android.view.PixelCopy.SUCCESS && !noStillNoted) {
                    noStillNoted = true
                    app.tiviate.data.EventLog.note("Player", "No still of the last picture (code $result): switching channels goes through black here")
                }
            }, main)
            holding = true
        }
        main.postDelayed(letGo, HELD_MS)
    }

    private fun dropHeldPicture() {
        main.removeCallbacks(letGo)
        holdNumber++
        holding = false
        held.value = null
    }

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            // A moment later: the layer may still be taking the new picture's size, which clears it once more.
            // With another size the layer is made anew, and is black until it is: longer then (Reddit, Beneficial_Pool7643:
            // black only when the next channel is in another group).
            main.removeCallbacks(letGo)
            val size = player.videoSize
            val sameSize = held.value?.let { it.width == size.width && it.height == size.height } != false
            main.postDelayed(letGo, if (sameSize) HELD_TAIL_MS else HELD_RESIZE_MS)
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) bitrate.reset() // what waited is thrown away
        }

        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            // GitHub #172: once a channel's subtitles come as pictures, the picture-subtitle position applies (until the next channel).
            if (!_state.value.pictureSubtitles && cueGroup.cues.any { it.bitmap != null }) _state.update { it.copy(pictureSubtitles = true) }
            val send = onCueText ?: return
            // Text only: subtitles sent as pictures (DVB) have no words to translate.
            send(cueGroup.cues.mapNotNull { it.text?.toString()?.trim()?.ifEmpty { null } }.joinToString("\n").ifEmpty { null })
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            noteArchiveSeekable(timeline)
            checkArchiveWindow(timeline)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _state.update { it.copy(isBuffering = playbackState == Player.STATE_BUFFERING || handingOver) }
            if (playbackState == Player.STATE_BUFFERING && request?.played == true && pausedAtMs == null && !stallNoted) {
                stallNoted = true
                // Little buffered: the data came too slowly. Seconds buffered: the decoders or the sound clock held playback up.
                val shown = player.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount }
                app.tiviate.data.EventLog.note(
                    "Player",
                    "Waiting for data ${(SystemClock.elapsedRealtime() - playingSinceMs) / 1000} s after it started: " +
                        "${player.totalBufferedDuration} ms buffered, ${shown ?: "?"} frames shown, $droppedFrames dropped",
                )
            }
            // Live TV never "ends": the provider closed the connection (or the HLS list ended), so reconnect
            // instead of leaving a frozen picture with no spinner.
            if (playbackState == Player.STATE_ENDED && request != null && pausedAtMs == null && !archiveGoesOnToNow() && onEnded?.invoke() != true) {
                reconnector.onIssue(PlaybackIssue.NO_CONNECTION, "Stream ended")
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                reconnector.onPlaying()
                layerRenewed = false
                request?.let {
                    if (!it.played) {
                        // The settings that change what is heard, for a report on a silent channel (TOX3 reports).
                        val how = listOfNotNull(
                            if (settings.liveRewind) "rewind" else null, if (settings.useTunneling) "tunneling" else null,
                            if (settings.stereoUpmix) "stereo upmix enabled" else null,
                            if (settings.volumeBoostDb > 0) "volume boost +${settings.volumeBoostDb} dB" else null,
                            if (settings.nightMode) "night mode" else null,
                            if (settings.audioPassthrough) null else "passthrough off", if (settings.preferSoftwareAudio) "software audio" else null, if (settings.preferSoftwareDecoder) "software video" else null,
                            if (settings.matchRefreshRate) "refresh rate match" else null,
                            if (allAudioPath) "every sound track" else null,
                            if (subtitleOffsetMs != 0) "subtitle sync ${if (subtitleOffsetMs > 0) "+" else ""}${subtitleOffsetMs} ms" else null,
                        ).joinToString(", ")
                        app.tiviate.data.EventLog.note("Player", "Playing ${app.tiviate.data.Logs.archiveForm(it.url)}" + if (how.isEmpty()) "" else " ($how)")
                        playingSinceMs = SystemClock.elapsedRealtime()
                        val film = player.isCurrentMediaItemSeekable && !player.isCurrentMediaItemLive && player.duration != C.TIME_UNSET
                        request = it.copy(played = true, film = film)
                        if (it.url.startsWith(app.tiviate.data.stalker.StalkerLinks.SCHEME + "://")) app.tiviate.data.stalker.StalkerLinks.played(it.url)
                    }
                }
            }
            _state.update {
                it.copy(
                    isPlaying = isPlaying,
                    error = if (isPlaying) null else it.error,
                    issue = if (isPlaying) null else it.issue,
                    retrying = if (isPlaying) 0 else it.retrying,
                    notice = if (isPlaying) null else it.notice,
                )
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            _state.update { it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            answers.reset()
            // A track switch is asynchronous: the pickers redraw when the list they chose from finally changed.
            _state.update { it.copy(tracksVersion = it.tracksVersion + 1) }
            // A radio channel has no first picture to wait for.
            if (!tracks.isEmpty && tracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }) dropHeldPicture()
            if (!audioChecked && restoreAudio()) Unit else if (settings.preferSurround && !surroundChecked) preferSurround(tracks)
            if (!subtitlesChecked && !restoreSubtitles()) englishChannelSubtitles(tracks)
            keepPicks()
            if (!tracks.isEmpty) describeTracks(tracks).takeIf { it != tracksNoted }?.let { tracksNoted = it; app.tiviate.data.EventLog.note("Player", "Tracks: $it") }
            // Raima (TOX3, reports #152 #153): HD channels played without sound, no audio track at all. Their HLS playlist names only
            // the video codec, and Media3's quick start believes it. Once per link: start again, reading the stream itself.
            val r = request
            if (r != null && hlsReadStream != r.url && player.currentMediaItem?.localConfiguration?.mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8 &&
                tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO } && tracks.groups.none { it.type == C.TRACK_TYPE_AUDIO }
            ) {
                hlsReadStream = r.url
                app.tiviate.data.EventLog.note("Player", "No sound track listed: reading the stream itself")
                main.post { startCurrent(keepPlace = true) }
                return
            }
            val video = tracks.selectedFormat(C.TRACK_TYPE_VIDEO)
            val audio = tracks.selectedFormat(C.TRACK_TYPE_AUDIO)
            _state.update {
                it.copy(
                    frameRate = video?.frameRate?.takeIf { f -> f > 0 } ?: it.frameRate, audioLabel = audio?.let(::audioBadge),
                    audioLanguages = tracks.formats(C.TRACK_TYPE_AUDIO).map { f -> f.language },
                    // Not the closed captions Tiviate offers on every MPEG-TS channel: those may well be empty.
                    subtitleLanguages = tracks.formats(C.TRACK_TYPE_TEXT).filterNot { f -> isClosedCaptions(f) && f.language == null }.map { f -> f.language },
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) = handleError(error)
    }

    // Declared after the listener/runnables above: Kotlin initialises properties in order.
    // Before the player: buildPlayer() attaches it.
    private val analytics = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
        ) {
            answers.reset()
            videoDecoderKept = false
            videoDecoderName = decoderName
            noteDecoder("video $decoderName")
        }

        override fun onAudioDecoderInitialized(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
        ) {
            answers.reset()
            audioDecoderName = decoderName
            noteDecoder("audio $decoderName")
        }

        override fun onAudioTrackInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            if (!androidx.media3.common.util.Util.isEncodingLinearPcm(audioTrackConfig.encoding)) {
                noteDecoder("sound sent undecoded (${undecodedName(audioTrackConfig.encoding)})" + if (audioTrackConfig.offload) ", offload" else "")
            }
        }

        override fun onDroppedVideoFrames(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            this@Media3Engine.droppedFrames += droppedFrames
        }
    }

    private fun noteDecoder(what: String) {
        if (decodersNoted.add(what)) app.tiviate.data.EventLog.note("Player", "Decoder: $what")
    }

    /** Before [player]: building the first one sets it. */
    private var loadControl: RealLoadControl? = null
    var player: ExoPlayer = buildPlayer(settings)
        private set

    init {
        watchdog.bufferingLimitMs = stuckLimitMs(settings.stuckRestartSec, inPieces)
        applyPreferences(settings)
        main.post(tick)
    }

    /**
     * "For all channels" choices: the preferred audio language, and subtitles on (with a language)
     * or off. Per-channel picks are overrides that a channel change clears again.
     * [textDefaultChanged]: this call follows a change of the "for all channels" subtitle choice, which may overrule a channel's own pick.
     */
    private fun applyPreferences(s: AppSettings, keepOverrides: Boolean = false, textDefaultChanged: Boolean = false) {
        val builder = player.trackSelectionParameters.buildUpon()
            .apply { if (!keepOverrides) clearOverrides() }
            .setPreferredAudioLanguages(*listOfNotNull(s.preferredAudioLanguage).toTypedArray())
            .setPreferredTextLanguages(*listOfNotNull(s.preferredTextLanguage.takeIf { s.subtitlesForAll }).toTypedArray())
            .setSelectUndeterminedTextLanguage(s.subtitlesForAll)
            // Highest quality by default; "automatic" lets the stream drop to a lower one on a slow connection.
            .setForceHighestSupportedBitrate(s.highestQuality)
        // A channel's own subtitle choice (on or off) is in force while it plays: changing an unrelated
        // preference (audio language, quality) must not turn it back off or on.
        val ownPick = keepOverrides && !textDefaultChanged && request?.channelKey?.let { textPicks.containsKey(it) } == true
        if (!ownPick) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !s.subtitlesForAll)
            // The new default overrules the old pick; a stale override or remembered pick would win it back.
            if (textDefaultChanged) {
                builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                // The "all channels" choice overrules every channel's remembered pick, not just the one playing.
                textPicks.clear()
            }
        }
        player.trackSelectionParameters = builder.build()
    }

    // Hardware tunneling bypasses PCM processing. Preserve the user's preference for later.
    private val AppSettings.useTunneling get() = tunneling && !videoTextureView && !stereoUpmix && volumeBoostDb == 0 && !nightMode && !speedChanged

    private fun buildPlayer(s: AppSettings): ExoPlayer {
        val renderers = object : DefaultRenderersFactory(context) {
            // Audio sync: the picture follows the audio clock, so shifting the reported clock shifts sound against picture.
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? {
                // Without a Context the sink defaults to PCM only, forcing Dolby/DTS decoding.
                @Suppress("DEPRECATION")
                val builder = if (s.audioPassthrough && !speedChanged && !soundDamaged) DefaultAudioSink.Builder(context) else DefaultAudioSink.Builder()
                val processors = mutableListOf<androidx.media3.common.audio.AudioProcessor>()
                // Volume boost and night mode: only in the chain while one is on, so the sound path is unchanged otherwise.
                if (s.volumeBoostDb > 0 || s.nightMode) processors += Loudness(s.volumeBoostDb, s.nightMode)
                if (s.stereoUpmix) {
                    val fullStereo = s.stereoUpmixMode == StereoUpmixMode.FULL_STEREO
                    processors += StereoUpmix(fullStereo, { rearSpeakerPercent }) { rate -> supportsPcm51(context, rate) }
                }
                // Live subtitles (a test, off by default): a copy of the sound for the speech-to-text; nothing changes otherwise.
                if (s.aiLiveSubtitles) processors += androidx.media3.exoplayer.audio.TeeAudioProcessor(app.tiviate.data.ai.LiveCaptions)
                if (processors.isNotEmpty()) builder.setAudioProcessors(processors.toTypedArray())
                val sink = builder.setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .build()
                return object : SteadySoundSink(sink, onHole = { us -> if (soundHoles++ == 0) app.tiviate.data.EventLog.note("Player", "Part of the sound is missing (${us / 1000} ms): silence in its place") }) {
                    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                        return shiftAudioClock(super.getCurrentPositionUs(sourceEnded), audioOffsetUs)
                    }
                }
            }

            // Media3's own renderer makes way for ours (SteadyVideo.kt), built as it builds its own.
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector, enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener, allowedVideoJoiningTimeMs: Long,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
                val at = out.indexOfFirst { it.javaClass == androidx.media3.exoplayer.video.MediaCodecVideoRenderer::class.java }
                if (at < 0) return
                val decoders = codecAdapterFactory
                out[at] = SteadyVideoRenderer(
                    androidx.media3.exoplayer.video.MediaCodecVideoRenderer.Builder(context)
                        .setCodecAdapterFactory { OrderedCodec(decoders.createAdapter(it), depth = { keptForOrder }) }
                        .setMediaCodecSelector(mediaCodecSelector).setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                        .setEnableDecoderFallback(enableDecoderFallback).setEventHandler(eventHandler).setEventListener(eventListener)
                        .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
                    newDecoder = { decoderEachChannel },
                    keepOverSize = { decoder -> (!newDecoderForSize && !needsNewDecoderForSize(decoder)).also { keptOverSize = it } },
                    refreshNs = ::screenRefreshNs,
                ) { timeUs ->
                    val mixed = SentPictures.fields && SentPictures.wholes && !fieldsJoined
                    if (outOfOrder.onFrame(timeUs) || mixed && mixedOrder.onFrame(timeUs)) main.post { decoderOutOfOrder() }
                }
            }

            // GitHub #172: DVB subtitles (pictures, in MPEG-TS) reach the text renderer undecoded, and nothing was drawn.
            // Legacy decoding hands them to Media3's own DVB decoder; other subtitles take the same path as before.
            // Found by rodvieirasilva (PR #136).
            override fun buildTextRenderers(
                context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: android.os.Looper,
                extensionRendererMode: Int, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                out.add(androidx.media3.exoplayer.text.TextRenderer(output, outputLooper).apply { experimentalSetLegacyDecodingEnabled(true) })
            }
        }
            .setEnableDecoderFallback(true)
            // FFmpeg audio only when the device has no decoder for the track (AC3/DTS on many TV chips).
            .setExtensionRendererMode(if (s.preferSoftwareAudio || softwareAudio) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val softwareFirst = s.preferSoftwareDecoder || softwareVideo
        renderers.setMediaCodecSelector { mimeType, secure, tunneling ->
            val all = MediaCodecUtil.getDecoderInfos(mimeType, secure, tunneling)
            // Reports 327 and 336 (Galaxy S24/S25): every Full HD channel with MP2 sound stayed loading on Samsung's own MP2
            // decoder, while 720p channels with AAC played. FFmpeg's takes MP2 there, as VLC and Kodi decode it.
            if (mimeType == MimeTypes.AUDIO_MPEG_L2 && FFMPEG_MP2) return@setMediaCodecSelector all.filterNot { it.name.startsWith(SAMSUNG_CODEC) }
            val ordered = if (softwareFirst) all.sortedBy { it.hardwareAccelerated } else all
            ordered.filterNot { it.name in avoidedNow }.ifEmpty { ordered }
        }

        val preset = s.bufferPreset
        val loadControl = RealLoadControl(preset, bufferLimitBytes(Runtime.getRuntime().maxMemory())).also { this.loadControl = it }
        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(buildUponParameters().setTunnelingEnabled(s.useTunneling)) // tunnelling needs a SurfaceView
        }
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Report #237 (Vontar X3): the video's decoder let go of the screen slower than Media3's 2 s, which ended
            // playback ("Detaching surface timed out") as the picture moved between the guide's preview and fullscreen.
            // The remote waits meanwhile, and Android calls an app hung after 5 s: it was 8 s (report 507).
            .setDetachSurfaceTimeoutMs(4_000)
            .build()
            .apply {
                videoChangeFrameRateStrategy = frameRateStrategy(s)
                // shortcut: tunnelled playback reports no frames here, so a TS stream's rate stays unknown with tunnelling on.
                setVideoFrameMetadataListener { presentationTimeUs, _, format, _ ->
                    if (format.frameRate <= 0) frameRateMeter.onFrame(presentationTimeUs)?.let { fps ->
                        if (_state.value.frameRate != fps) _state.update { s -> s.copy(frameRate = fps) }
                    }
                }
                playWhenReady = true
                addListener(listener)
                addAnalyticsListener(analytics)
            }
    }

    /**
     * The video asks the screen for its frame rate only with "Match refresh rate" on. Asked by default, Android 14 TVs
     * with QMS (Google TV Streamer) switched the refresh rate on every channel and the picture froze while the sound
     * went on (Reddit: two Streamer viewers, and "A14 QMS: audio plays, video does not").
     */
    private fun frameRateStrategy(s: AppSettings) =
        if (s.matchRefreshRate) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF

    /** Rebuilds the player when buffer/decoder/tunneling settings change, resuming the current channel. */
    fun reconfigure(newSettings: AppSettings) {
        val needsRebuild = newSettings.bufferPreset != settings.bufferPreset ||
            newSettings.preferSoftwareDecoder != settings.preferSoftwareDecoder ||
            newSettings.preferSoftwareAudio != settings.preferSoftwareAudio ||
            newSettings.audioPassthrough != settings.audioPassthrough ||
            newSettings.stereoUpmixMode != settings.stereoUpmixMode ||
            newSettings.volumeBoostDb != settings.volumeBoostDb ||
            newSettings.nightMode != settings.nightMode ||
            newSettings.tunneling != settings.tunneling ||
            newSettings.videoTextureView != settings.videoTextureView ||
            // The subtitle clock is chosen when the media source is built: rebuild to apply it now.
            newSettings.ts != settings.ts ||
            newSettings.hlsAllAudio != settings.hlsAllAudio ||
            newSettings.aiLiveSubtitles != settings.aiLiveSubtitles
        val prefsChanged = newSettings.preferredAudioLanguage != settings.preferredAudioLanguage ||
            newSettings.subtitlesForAll != settings.subtitlesForAll ||
            newSettings.preferredTextLanguage != settings.preferredTextLanguage ||
            newSettings.highestQuality != settings.highestQuality
        val subtitlesForAllChanged = newSettings.subtitlesForAll != settings.subtitlesForAll
        audioOffsetUs = newSettings.audioOffsetMs * 1_000L
        if (newSettings.subtitleOffsetMs != settings.subtitleOffsetMs) subtitleOffsetUs = newSettings.subtitleOffsetMs * 1_000L
        watchdog.bufferingLimitMs = stuckLimitMs(newSettings.stuckRestartSec, inPieces)
        rearSpeakerPercent = newSettings.rearSpeakerPercent
        settings = newSettings
        player.videoChangeFrameRateStrategy = frameRateStrategy(newSettings)
        if (!needsRebuild) {
            // Keeps this channel's own picks: a subtitle chosen "for all channels" reset its sound track to the first (GitHub #137).
            if (prefsChanged) applyPreferences(newSettings, keepOverrides = true, textDefaultChanged = subtitlesForAllChanged)
            return
        }
        replacePlayer()
        if (request != null) startCurrent(keepPlace = true)
    }

    /** A new player in the old one's place, there too in a film: it started the film over (a new decoder, another speed). */
    private fun replacePlayer() {
        val at = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition
        player.removeListener(listener)
        player.release()
        player = buildPlayer(settings)
        player.seekTo(at)
        applyPreferences(settings)
        showPlayer()
        // A new player starts with no tracks listed: put the channel's own audio/subtitle picks back as they arrive.
        audioChecked = false
        surroundChecked = false
        subtitlesChecked = false
        tracksNoted = null
    }

    override fun play(
        url: String, headers: Map<String, String>, userAgent: String, channelKey: String, startAtMs: Long, drm: DrmSpec?, manifestMime: String?,
        alternatives: List<String>, subtitle: ExternalSubtitle?, quick: Boolean,
    ) {
        main.removeCallbacks(retryRunnable)
        val waited = SystemClock.elapsedRealtime() - requestedAtMs
        // A picture that jerks leaves no line of its own: what a channel that played was given and showed, for the report.
        if (request?.played == true && !mpvActive && waited >= 10_000) playedNote(player, waited)?.let { app.tiviate.data.EventLog.note("Player", it) }
        holdPicture()
        // Leaving a channel that hung the player: the next one doesn't wait for the 6 s to pass.
        if (!mpvActive && answers.silentMs(SystemClock.uptimeMillis()) >= 2_500) {
            answers.reset()
            app.tiviate.data.EventLog.note("Player", "The player didn't answer as the channel was left ($videoDecoderName): a new one")
            rebuildBeforeStart = true
            surfaceHeld = true
        }
        leaveMpv()
        layerRenewed = false
        mpvTried = false
        mpvRestarts = 0
        // Reports 327, 336: viewers left channels that never started before the 20 s check, so the log never said which
        // decoder held them. Now a channel left loading after 3 s or more notes how far each decoder got.
        if (request?.played == false && player.playbackState == Player.STATE_BUFFERING && waited >= 3_000) {
            app.tiviate.data.EventLog.note("Player", "Left after ${waited / 1000} s without starting (${player.totalBufferedDuration} ms loaded); ${decoderCounts(player)}")
        }
        requestedAtMs = SystemClock.elapsedRealtime()
        restartGuard.changing(
            "${player.videoFormat?.let { "${it.sampleMimeType} ${it.width}×${it.height}, ${_state.value.frameRate ?: "?"} fps, $videoDecoderName" } ?: "nothing"} → " +
                "${app.tiviate.data.Logs.clean(app.tiviate.data.Logs.archiveForm(url))}, screen ${screenRate()} Hz",
        )
        plutoSid = java.util.UUID.randomUUID().toString()
        request = Request(
            workingUrl[channelKey]?.takeIf { StreamFallback.otherFormat(it) == url } ?: url, headers, userAgent, channelKey,
            originalUrl = url, startAtMs = startAtMs, drm = drm, manifestMime = manifestMime, alternatives = alternatives, subtitle = subtitle,
        )
        reconnector.reset()
        reconnector.quick = quick
        pausedAtMs = null
        rewound = false
        archiveOffsetMs = 0
        archiveUnseekable = false
        archiveGrowing = false
        main.removeCallbacks(reopenRunnable)
        reopenAt = null
        if (soundOff) {
            soundOff = false
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false).build()
        }
        applyPreferences(settings) // a new channel starts from the "for all channels" choices
        surroundChecked = false
        audioChecked = false
        subtitlesChecked = false
        tracksNoted = null
        decodersNoted.clear()
        stallNoted = false
        droppedFrames = 0
        frameRateMeter.reset()
        tunnelledRate.reset()
        if (player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f) // a film's speed never carries over
        if (speedChanged) { speedChanged = false; rebuildBeforeStart = true } // the viewer's sound and tunnelling again
        // The video decoder this channel needed (the device's or the software one): a new player when it differs.
        val wantSoftware = channelKey in softwareVideoChannels
        if (wantSoftware != softwareVideo) { softwareVideo = wantSoftware; rebuildBeforeStart = true }
        val damaged = channelKey in damagedSoundChannels
        if (damaged != soundDamaged) { soundDamaged = damaged; rebuildBeforeStart = true }
        // GitHub #241: without IDR frames, a decoder handed on from another channel broke this picture and the next channels' too.
        if (channelKey in newDecoderChannels || channelKey in nonIdrHlsChannels) rebuildBeforeStart = true
        val avoid = avoidedDecoders[channelKey].orEmpty()
        if (avoid != avoidedNow) { avoidedNow = avoid; rebuildBeforeStart = true }
        _state.value = PlaybackState(channelKey = channelKey, isBuffering = true)
        // A channel the viewer gave the second player, or one it rescued earlier this run, starts on it.
        if (secondPlayerFits() && (SecondPlayerChannels.chosen(context, channelKey) || channelKey in mpvLearned) && startMpv("chosen for this channel")) return
        startCurrent()
    }

    /** Live channels only: films seek and resume, archives move through time, DRM needs the device's protection. */
    private fun secondPlayerFits(): Boolean = request?.let { it.drm == null && !isFilm() } == true

    /** A picture or format problem; a refusal, a missing channel or no connection would meet mpv the same way. */
    private fun secondPlayerHelps(issue: PlaybackIssue) = issue == PlaybackIssue.UNSUPPORTED_FORMAT || issue == PlaybackIssue.UNKNOWN

    private fun startMpv(reason: String): Boolean {
        val r = request ?: return false
        val view = boundView ?: return false.also { app.tiviate.data.EventLog.note("Player", "The second player can't start: no video view") }
        // Report 480: right after a screen change the picture's surface isn't there yet: mpv starts as it comes.
        (view.videoSurfaceView as? android.view.SurfaceView)?.takeIf { it.holder.surface?.isValid != true && mpv.available() }?.let { return waitForSurface(it, reason) }
        val surface = when (val v = view.videoSurfaceView) {
            is android.view.SurfaceView -> v.holder.surface?.takeIf { it.isValid }
            is android.view.TextureView -> v.surfaceTexture?.let { android.view.Surface(it) }
            else -> null
        } ?: return false.also { app.tiviate.data.EventLog.note("Player", "The second player can't start: no video surface (${view.videoSurfaceView?.javaClass?.simpleName})") }
        if (!mpv.available()) return false
        mpvTried = true
        main.removeCallbacks(retryRunnable)
        reconnector.reset()
        handingOver = false
        player.stop()
        dropBuffer()
        // Media3 lets go of the surface; the black curtain it shows without a player would cover mpv's picture.
        view.player = null
        view.setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
        (view.videoSurfaceView as? android.view.SurfaceView)?.holder?.addCallback(mpvSurface)
        if (!mpv.start(r.url, r.headers, r.userAgent, surface)) { restoreMedia3View(); return false }
        mpvActive = true
        app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)}: the second player (mpv) plays it ($reason)")
        _state.update { it.copy(channelKey = r.channelKey, isBuffering = true, isPlaying = false, issue = null, issueDetail = null, error = null, retrying = 0, notice = null) }
        return true
    }

    /** Undoes a [waitForSurface] still waiting; [surfaceWaitReason] is what it waits for. */
    private var surfaceWait: (() -> Unit)? = null
    private var surfaceWaitReason: String? = null

    private fun cancelSurfaceWait() {
        surfaceWait?.invoke()
        surfaceWait = null
        surfaceWaitReason = null
    }

    /**
     * Report 480: mpv for this channel once [v]'s surface is there (it comes with the screen); the usual player after 3 s
     * without one. True: the channel is taken care of either way.
     */
    private fun waitForSurface(v: android.view.SurfaceView, reason: String): Boolean {
        val key = request?.channelKey ?: return false
        cancelSurfaceWait()
        fun stillWanted() = request?.channelKey == key && !mpvActive
        val created = object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                main.post { if (stillWanted()) { cancelSurfaceWait(); if (!startMpv(reason)) startCurrent() } }
            }
            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
        }
        val giveUp = Runnable {
            if (stillWanted()) {
                cancelSurfaceWait()
                app.tiviate.data.EventLog.note("Player", "The second player can't start: no video surface came; the usual player plays it")
                startCurrent()
            }
        }
        v.holder.addCallback(created)
        main.postDelayed(giveUp, SURFACE_WAIT_MS)
        surfaceWait = { v.holder.removeCallback(created); main.removeCallbacks(giveUp) }
        surfaceWaitReason = reason
        _state.update { it.copy(channelKey = key, isBuffering = true, isPlaying = false) }
        return true
    }

    /** Back to Media3 (a new channel, a stop, or the viewer's choice). */
    private fun leaveMpv() {
        cancelSurfaceWait()
        mpvSuspended = false
        if (!mpvActive) return
        mpvActive = false
        mpvPlayer?.stop()
        restoreMedia3View()
    }

    private fun restoreMedia3View() {
        val view = boundView ?: return
        (view.videoSurfaceView as? android.view.SurfaceView)?.holder?.removeCallback(mpvSurface)
        view.setShutterBackgroundColor(android.graphics.Color.BLACK)
        if (mpvPlayer?.holdsTheScreen == true) surfaceHeld = true
        showPlayer()
    }

    /** The picture's surface is still held by a decoder or an mpv that hangs. */
    private var surfaceHeld = false
    /** A decoder that couldn't start was tried again on a new surface since the channel was opened or last played. */
    private var layerRenewed = false

    /**
     * The player on the screen. Reports 489, 496, 507: an mpv or a decoder that stopped answering keeps the picture's surface,
     * and every channel after it failed as "unsupported format" (a decoder can't be set up on a surface another one holds)
     * until the screen was built again. Taken out of the screen and put back, the video's layer gets a new one (hiding it
     * doesn't: Media3 keeps the surface as long as the layer is attached). The player waits for it, as the old one still
     * looks usable meanwhile.
     */
    private fun showPlayer() {
        val view = boundView ?: return
        val layer = view.videoSurfaceView as? android.view.SurfaceView
        val frame = layer?.parent as? android.view.ViewGroup
        if (surfaceHeld && frame != null) {
            surfaceHeld = false
            view.player = null
            layer.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                    main.post { holder.removeCallback(this) }
                    if (boundView === view && !mpvActive) view.player = player
                }
                override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
            })
            val place = frame.indexOfChild(layer)
            frame.removeView(layer)
            frame.addView(layer, place)
            return
        }
        view.player = player
    }

    /** For tests: the playback thread hangs for [ms], as in a decoder that doesn't return (report 507). */
    @androidx.annotation.VisibleForTesting
    fun hangPlayer(ms: Long) { android.os.Handler(player.playbackLooper).post { Thread.sleep(ms) } }

    /** For tests: the second player stops answering while it plays. */
    @androidx.annotation.VisibleForTesting
    fun hangSecondPlayer(ms: Long) { mpvPlayer?.hang(ms) }

    /** mpv's picture was put away with its surface ([mpvSurface]): it comes back with the surface. */
    private var mpvSuspended = false

    /**
     * The video surface comes and goes with the screen (the app hidden, the layout rebuilt): mpv follows it. Its video track
     * goes off before the surface goes and on again with it: taking mpv's picture output away mid-stream stalled it, and
     * with it the app as it left the screen. The sound goes on meanwhile.
     */
    private val mpvSurface = object : android.view.SurfaceHolder.Callback {
        override fun surfaceCreated(holder: android.view.SurfaceHolder) {
            if (!mpvActive) return
            if (!mpvSuspended) { mpvPlayer?.attach(holder.surface); return }
            mpvSuspended = false
            mpvPlayer?.resumeVideo(holder.surface)
        }
        override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = Unit
        override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
            if (!mpvActive) return
            mpvSuspended = true
            mpvPlayer?.suspendVideo()
        }
    }

    private val mpvListener = object : MpvPlayer.Listener {
        override fun onPlaying() {
            if (!mpvActive) return
            request = request?.copy(played = true)
            request?.channelKey?.let(mpvLearned::add)
            _state.update { it.copy(isPlaying = true, isBuffering = false, retrying = 0, tracksVersion = it.tracksVersion + 1) }
            dropHeldPicture()
        }
        override fun onBuffering(buffering: Boolean) { if (mpvActive) _state.update { it.copy(isBuffering = buffering) } }
        override fun onTracks() {
            if (!mpvActive) return
            val tracks = mpvPlayer?.tracks().orEmpty()
            _state.update { s ->
                s.copy(
                    tracksVersion = s.tracksVersion + 1,
                    audioLanguages = tracks.filter { it.type == "audio" }.map { it.language },
                    subtitleLanguages = tracks.filter { it.type == "sub" }.map { it.language },
                )
            }
        }
        override fun onStopped(error: Boolean, detail: String) {
            if (!mpvActive) return
            val r = request ?: return
            // A live stream the server closed after it played: mpv opens it again, a few times a tune.
            if (r.played && mpvRestarts < MPV_RESTARTS) {
                mpvRestarts++
                app.tiviate.data.EventLog.note("Player", "The second player lost the stream ($detail): opening it again")
                val view = boundView
                val surface = (view?.videoSurfaceView as? android.view.SurfaceView)?.holder?.surface?.takeIf { it.isValid }
                if (surface != null && mpv.start(r.url, r.headers, r.userAgent, surface)) { _state.update { it.copy(isBuffering = true) }; return }
            }
            app.tiviate.data.EventLog.note("Player", "The second player couldn't play it either ($detail)")
            request?.channelKey?.let(mpvLearned::remove)
            leaveMpv()
            gaveUp(PlaybackIssue.UNSUPPORTED_FORMAT, detail)
        }
    }

    /**
     * Options → Player: this channel plays with the other player, from now on (remembered for the channel). Null when it
     * can't: the second player isn't in this build, or the channel is a film, an archive or protected.
     */
    fun switchPlayer(): Boolean? {
        val r = request ?: return null
        if (!secondPlayerFits()) return null.also { app.tiviate.data.EventLog.note("Player", "Options → Player: a film, an archive or a protected channel stays with the usual player") }
        if (!mpv.available()) return null
        val toMpv = !mpvActive
        SecondPlayerChannels.choose(context, r.channelKey, toMpv)
        if (toMpv) return if (startMpv("chosen in the options")) true else null
        mpvLearned.remove(r.channelKey)
        leaveMpv()
        mpvTried = true // stays on Media3 for this tune
        reconnector.reset()
        _state.update { it.copy(isBuffering = true, issue = null, error = null, issueDetail = null) }
        startCurrent()
        return false
    }

    /** A film keeps its place when reconnecting or resuming after a long pause. */
    private fun isFilm(): Boolean = request?.film == true || archiveSpan != null

    private fun startCurrent(keepPlace: Boolean = false) {
        val r = request ?: return
        if (mpvActive) return // the second player has the channel; a late retry must not start Media3 beside it
        allAudioPath = false // set again below, once the source is built
        keptOverSize = false
        takenBefore = 0
        if (rebuildBeforeStart) {
            rebuildBeforeStart = false
            player.removeListener(listener)
            player.release()
            player = buildPlayer(settings)
            applyPreferences(settings)
            showPlayer()
        }
        // An archive that can't seek would start over (Media3 plays such a stream from its start): it reopens at its place.
        if (keepPlace && archiveUnseekable && player.playbackState != Player.STATE_ENDED) {
            archiveLinkAt(r, archiveOffsetMs + player.currentPosition)?.let { request = it; return startCurrent() }
        }
        handingOver = false
        // A film reconnecting mid-way carries on where it was (at its end it starts again, as before). So does live TV
        // the viewer rewound: reconnecting must not throw them back to the live picture.
        val place = if (keepPlace && (isFilm() || rewound) && player.playbackState != Player.STATE_ENDED) player.currentPosition
            else r.startAtMs.takeIf { it > 0 && !r.played }
                // An archive starts at the programme's start: some servers hand it as a list the player reads as live, whose
                // default place is its live end, "now" (GitHub #16, EDEM). 1 ms, not 0: Media3 reads a start of 0 as "no start given".
                ?: 1L.takeIf { archiveSpan != null }
        // (A reconnecting archive stays where it was too: starting over would replay what was seen.)
        startCount++
        main.removeCallbacks(retryRunnable)
        reconnector.onStarted()
        frozenPicture.reset()
        jerking.reset()
        videoDecoderKept = true // until a new one starts
        keptForOrder = putInOrder[r.channelKey] ?: 0
        bitrate.reset()
        outOfOrder.reset()
        mixedOrder.reset()
        SentPictures.reset()
        soundHoles = 0
        loadControl?.untrueMs = 0
        val arrived = Arrived().also { loadControl?.arrived = it }
        // A player-side client: same pool as the app's, plus the catch-up end tag (see SealCatchupInterceptor).
        val network = OkHttpDataSource.Factory(http.newBuilder().addInterceptor(SealCatchupInterceptor()).addInterceptor(ManifestTokenInterceptor()).addInterceptor(LiveListInterceptor()).build())
            .setUserAgent(r.userAgent)
            .setDefaultRequestProperties(r.headers)
            .setTransferListener(arrivals)
        // Links go over the network; recordings (file://) and picked files (content://) are read locally, recordings on the
        // network folder (smb://) from there.
        // Stalker portal channels are stored as stalker:// links: each connect (and reconnect) asks the portal for a fresh one.
        val dataSource = androidx.media3.datasource.ResolvingDataSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(context) { SmbOrOther(network.createDataSource()) { app.tiviate.data.record.NasConfig.from(settings) } }) { spec ->
            val proxied = UdpProxy.rewrite(spec.uri.toString(), settings.udpProxy)
            if (proxied != spec.uri.toString()) spec.withUri(android.net.Uri.parse(proxied))
            else if (spec.uri.scheme != app.tiviate.data.stalker.StalkerLinks.SCHEME) {
                val own = withOwnPlutoSession(spec.uri.toString(), plutoSid)
                if (own == spec.uri.toString()) spec else spec.withUri(android.net.Uri.parse(own))
            }
            else spec.withUri(android.net.Uri.parse(app.tiviate.data.stalker.StalkerLinks.resolve(spec.uri.toString()) ?: throw java.io.IOException("The portal gave no link for this channel")))
                .withAdditionalHeaders(app.tiviate.data.stalker.StalkerLinks.headers(spec.uri.toString()))
        }
        // Rewind live TV: an ordinary live link plays from the buffer once it has a few seconds (else as usual).
        val local = if (bufferable(r)) bufferedLocal?.takeIf { bufferedLink == r.url && liveBuffer?.alive == true } ?: run { startBuffer(r); return } else null
        // What plays now isn't buffered (an archive, a film, DRM): the buffer of the channel before it lets go of its connection.
        if (local == null) dropBuffer()
        val item = MediaItem.Builder()
            .setUri(local ?: r.url)
            .setMimeType(if (local != null) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else r.forcedMime ?: r.manifestMime ?: StreamType.mimeFromUrl(r.url))
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build())
            .apply {
                r.subtitle?.let { s ->
                    val mime = if (s.path.endsWith(".vtt", ignoreCase = true)) androidx.media3.common.MimeTypes.TEXT_VTT else androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
                    setSubtitleConfigurations(
                        listOf(
                            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(java.io.File(s.path)))
                                .setMimeType(mime).setLanguage(s.language).setLabel(s.label).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build(),
                        ),
                    )
                }
            }
            .build()
        val live = archiveSpan == null && !r.channelKey.startsWith(VOD_KEY) && StreamType.lengthIsMadeUp(r.url)
        // Beta setting (Settings → Playback): off keeps main's extractors exactly; on adds the subtitle clock guard (SubtitleClock.kt).
        // A channel whose damaged sound ended it once goes through the same readers of ours, which leave such frames out.
        val syncSubtitleClock = settings.ts.syncDvbSubtitles || r.channelKey in damagedSoundChannels
        // Plain TS links hand the decoder whole pictures (WholePictures.kt) unless Settings → Playback turns it off; a
        // channel whose decoder gave its pictures out of order or too slowly gets the two fields of a picture as one input.
        val together = joinsFields(r.channelKey)
        fieldsJoined = together
        val extractors = FlvFixingExtractors(
            if (!settings.ts.wholePictures) (if (syncSubtitleClock) GUARDED_EXTRACTORS else EXTRACTORS)
            else SubtitleClockExtractorsFactory(EXTRACTORS, TS_PAYLOAD_READER_FLAGS, TS_SUBTITLE_FORMATS) {
                if (syncSubtitleClock) SubtitleClockPayloadReaderFactory(TS_PAYLOAD_READER_FLAGS, TS_SUBTITLE_FORMATS, wholePictures = true, joinFields = together)
                else WholePictureReaders(TS_PAYLOAD_READER_FLAGS, TS_SUBTITLE_FORMATS, together)
            },
        )
        val sized = if (live) androidx.media3.datasource.DataSource.Factory { LengthUnknown(dataSource.createDataSource()) } else dataSource
        val factory = DefaultMediaSourceFactory(sized, extractors)
        r.drm?.let { spec -> val manager = DrmSupport.sessionManager(spec, network); factory.setDrmSessionManagerProvider { manager } }
        // A kind of link this build has no player part for (rtsp://, Smooth Streaming): the error card, not a crash (report #132).
        val isHls = item.localConfiguration?.mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8
        inPieces = local == null && (isHls || item.localConfiguration?.mimeType == MimeTypes.APPLICATION_MPD)
        watchdog.bufferingLimitMs = stuckLimitMs(settings.stuckRestartSec, inPieces)
        // Reports 278, 279, 330 (setting, off by default): a live HLS channel read as one TS stream, so every sound PID is a track.
        // Not archives, films, DRM or the rewind buffer; a link that failed so before it played goes back to the HLS player.
        allAudioPath = settings.hlsAllAudio && isHls && live && local == null && r.drm == null && r.channelKey !in allAudioFailed
        hlsChannelKey = r.channelKey.takeIf { isHls && !allAudioPath && r.drm == null }
        val nonIdr = isHls && r.channelKey in nonIdrHlsChannels
        val rawSource = try {
            if (allAudioPath) {
                androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory({ HlsAsTsDataSource(dataSource.createDataSource()) }, extractors)
                    .createMediaSource(item.buildUpon().setMimeType(MimeTypes.VIDEO_MP2T).build())
            } else if (hlsReadStream == r.url && r.drm == null && isHls) {
                // Second try without trusting the playlist's CODECS; the subtitle clock guard when the setting is on.
                androidx.media3.exoplayer.hls.HlsMediaSource.Factory(dataSource).setAllowChunklessPreparation(false)
                    .setExtractorFactory(
                        ArrivingHlsExtractors(
                            if (syncSubtitleClock || together) SubtitleClockHlsExtractorFactory(ignorePlaylistCodecs = true, allowNonIdrKeyframes = nonIdr, joinFields = together)
                            else HlsIgnoringPlaylistCodecs(if (nonIdr) nonIdrHlsExtractors() else androidx.media3.exoplayer.hls.HlsExtractorFactory.DEFAULT),
                            arrived,
                        ),
                    )
                    .createMediaSource(item)
            } else if ((syncSubtitleClock || together) && isHls && r.drm == null) {
                // HLS segments get the subtitle clock guard (see SubtitleClock.kt); DRM keeps the default path.
                androidx.media3.exoplayer.hls.HlsMediaSource.Factory(dataSource)
                    .setExtractorFactory(ArrivingHlsExtractors(SubtitleClockHlsExtractorFactory(allowNonIdrKeyframes = nonIdr, joinFields = together), arrived)).createMediaSource(item)
            } else if (nonIdr && r.drm == null) {
                androidx.media3.exoplayer.hls.HlsMediaSource.Factory(dataSource).setExtractorFactory(ArrivingHlsExtractors(nonIdrHlsExtractors(), arrived)).createMediaSource(item)
            } else if (isHls && r.drm == null && r.subtitle == null) {
                // What the factory below makes of it too (it also joins a subtitle file and DRM), with the parts' real length noted.
                androidx.media3.exoplayer.hls.HlsMediaSource.Factory(sized)
                    .setExtractorFactory(ArrivingHlsExtractors(androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory(), arrived)).createMediaSource(item)
            } else factory.createMediaSource(item)
        } catch (e: IllegalStateException) {
            val kind = android.net.Uri.parse(r.url).scheme ?: "?"
            app.tiviate.data.EventLog.problem("Player", "No player for $kind links: ${e.cause?.message ?: e.message}")
            showIssue(PlaybackIssue.UNSUPPORTED_FORMAT, "$kind://")
            return
        }
        val source = SubtitleOffsetMediaSource(rawSource) { subtitleOffsetUs }
        if (place != null) player.setMediaSource(source, place) else player.setMediaSource(source, /* resetPosition = */ true)
        player.prepare()
        if (pausedAtMs == null) player.play() else player.pause()
    }

    /** Live (not a film or an archive), a web link with no DRM or DASH, and not already found unbufferable. */
    private fun bufferable(r: Request): Boolean = settings.liveRewind && !isFilm() && r.drm == null && unbufferable != r.url &&
        r.manifestMime != androidx.media3.common.MimeTypes.APPLICATION_MPD && (r.url.startsWith("http://") || r.url.startsWith("https://")) &&
        !r.url.substringBefore('?').endsWith(".mpd") && UdpProxy.rewrite(r.url, settings.udpProxy) == r.url

    /** The rewind buffer stops downloading and forgets what it kept: one-connection accounts need the connection back. */
    private fun dropBuffer() {
        bufferStart?.cancel()
        if (bufferedLink == null && liveBuffer?.alive != true) return
        liveBuffer?.clear()
        bufferedLink = null
        bufferedLocal = null
    }

    /** The buffer being started; what it leads to counts only while it is this one. */
    private var bufferStart: kotlinx.coroutines.Job? = null

    private fun startBuffer(r: Request) {
        // Asked for again (a retry, the app coming back) while it still starts: one download, and it plays once that is ready.
        if (bufferStart?.isActive == true && bufferedLink == r.url) return
        bufferStart?.cancel()
        val window = settings.liveRewindMinutes * 60_000L
        val buffer = liveBuffer?.takeIf { it.windowMs == window } ?: LiveBuffer(java.io.File(context.cacheDir, "live"), http, window).also { liveBuffer?.stop(); liveBuffer = it }
        bufferedLink = r.url
        bufferedLocal = null
        bufferStart = bufferScope.launch {
            val local = buffer.start(r.url, r.userAgent, r.headers)
            if (request?.url != r.url) return@launch // another channel meanwhile
            if (local == null) unbufferable = r.url else bufferedLocal = local
            bufferStart = null
            startCurrent()
        }
    }

    /** When the current channel was asked for (elapsed realtime). */
    private var requestedAtMs = 0L

    /** The box's own sound decoder failed: FFmpeg's from now on, for this run of the app (GitHub #88). */
    private var softwareAudio = false

    /** The box's own video decoder froze the picture: the software one from now on, for this run of the app (report #240). */
    private var softwareVideo = false

    /**
     * The channels that needed the software video decoder. GitHub #172: one stalled channel switched every channel to the
     * software decoder until Tiviate restarted, and a TV then played them all slowly and with greyish colours.
     */
    private val softwareVideoChannels = mutableSetOf<String>()
    /**
     * Channels whose picture froze once: they start on a decoder of their own, not the one kept from the channel before. In
     * the reports 13 of 14 such freezes came on a kept decoder, and the software decoder they went to is too slow for
     * Full HD on many boxes. A second freeze gives them the software one, for this run of the app.
     */
    private val newDecoderChannels = mutableSetOf<String>()
    /** Channels whose stream has its pictures too far behind its sound ([picturesBeforeStart]): said once each. */
    private val behindSound = mutableSetOf<String>()
    private val notDueNoted = mutableSetOf<String>()
    /** Channels the software video decoder was too slow for: they don't go to it again in this run of the app. */
    private val softwareTooSlow = mutableSetOf<String>()
    /** The smallest HD picture (width × height) it was too slow for in this run: no channel with one as large goes to it either. */
    private var softwareTooSlowFrom = Int.MAX_VALUE

    private fun softwareTooSlowFor(key: String?): Boolean =
        key in softwareTooSlow || player.videoFormat?.let { it.width * it.height >= softwareTooSlowFrom } == true

    private fun noteSoftwareTooSlow(key: String, video: androidx.media3.common.Format) {
        softwareTooSlow += key
        val size = video.width * video.height
        // Smaller ones no box is too slow for: something else kept it busy.
        if (size >= 1280 * 720) softwareTooSlowFrom = minOf(softwareTooSlowFrom, size)
    }

    /**
     * Channels whose damaged Dolby Digital sound ended them (reports 649, 663, 678): read by our own readers, and the sound
     * decoded here, as silence can take the place of what is missing only in decoded sound. For this run of the app.
     */
    private val damagedSoundChannels = mutableSetOf<String>()
    private var soundDamaged = false
    /** Holes filled with silence since the channel started ([SteadySoundSink], on the playback thread). */
    @Volatile private var soundHoles = 0

    private fun damagedSound(error: PlaybackException) =
        generateSequence<Throwable>(error) { it.cause }.any { it is IndexOutOfBoundsException || it.message == "Sample MIME type is null." }

    private fun isSoftwareDecoder(name: String?) = name != null && (name.startsWith("OMX.google.") || name.startsWith("c2.android."))
    /**
     * GitHub #221 (tv.team on an Amlogic box): HLS channels whose H.264 has no IDR frames at all. Media3's HLS reader then
     * marks no sample as a keyframe and gives the decoder nothing ("picture 0 in"); after such a stall the channel's I-frames
     * count as keyframes, as on plain TS links. Kept between runs: the channel then starts at once the next day too.
     */
    private val nonIdrPrefs get() = context.getSharedPreferences("non_idr_hls", Context.MODE_PRIVATE)
    private val nonIdrHlsChannels: MutableSet<String> = runCatching { nonIdrPrefs.getStringSet("channels", emptySet()).orEmpty().toMutableSet() }.getOrDefault(mutableSetOf())

    /** True when [key] is newly noted. */
    private fun noteNonIdr(key: String): Boolean {
        if (!nonIdrHlsChannels.add(key)) return false
        // shortcut: past 500 channels the list starts again, and those are found once more when they are next watched.
        if (nonIdrHlsChannels.size > 500) { nonIdrHlsChannels.clear(); nonIdrHlsChannels += key }
        runCatching { nonIdrPrefs.edit().putStringSet("channels", HashSet(nonIdrHlsChannels)).apply() }
        return true
    }

    /**
     * GitHub #221, report 481: seconds of the stream loaded, the sound decoding, and the picture's decoder given nothing.
     * That is such a channel, and it doesn't wait for the "stuck loading" time (20 s for some) to be read the other way.
     */
    private fun noPictureInput(p: ExoPlayer) {
        val hlsKey = hlsChannelKey ?: return
        if (hlsKey in nonIdrHlsChannels || p.videoFormat == null) return
        val video = p.videoDecoderCounters?.also { it.ensureUpdated() } ?: return
        val sound = p.audioDecoderCounters?.also { it.ensureUpdated() } ?: return
        // Sound sent undecoded (Dolby Digital) counts nothing in, only out (GitHub #221, jimmy4o4).
        if (video.queuedInputBufferCount != 0 || sound.queuedInputBufferCount + sound.renderedOutputBufferCount == 0) return
        noteNonIdr(hlsKey)
        app.tiviate.data.EventLog.note("Player", "No picture reaches the decoder with ${p.totalBufferedDuration} ms of the stream loaded: the stream's I-frames count as keyframes for this channel")
        main.removeCallbacks(retryRunnable)
        reconnector.reset()
        rebuildAndResume()
    }

    /**
     * The decoder took a second or more of pictures and gave none, or took a few and no more for 3 s (report 647: 8 in, 0 out,
     * with 22 s loaded): not waited for until the "stuck loading" time, 10-20 s.
     */
    private fun noPictureOutput() {
        val video = player.videoDecoderCounters?.also { it.ensureUpdated() } ?: return
        val now = SystemClock.elapsedRealtime()
        val taken = video.queuedInputBufferCount
        if (taken != takenBefore) { takenBefore = taken; takenSinceMs = now }
        if (settings.useTunneling || now - requestedAtMs < 5_000) return
        // Reports 810 and 812: Android's own decoder took over 1,000 pictures and gave none, a new one the same: another one.
        val name = videoDecoderName
        val key = request?.channelKey
        if (key != null && name != null && isSoftwareDecoder(name) && name !in avoidedNow && taken >= 100 && gaveNoPicture()) {
            avoidedDecoders[key] = avoidedDecoders[key].orEmpty() + name
            avoidedNow = avoidedDecoders.getValue(key)
            app.tiviate.data.EventLog.note("Player", "The video decoder $name took $taken pictures and gave none: another decoder for this channel")
            main.removeCallbacks(retryRunnable)
            reconnector.reset()
            rebuildAndResume()
            return
        }
        if (decoderEachChannel || softwareVideo) return
        if (taken == 0 || (taken < 30 && now - takenSinceMs < 3_000) || !gaveNoPicture()) return
        val overSize = keptOverSize
        if (overSize) learnNewDecoderForSize() else decoderEachChannel = true
        app.tiviate.data.EventLog.note("Player", "The video decoder ${videoDecoderName.orEmpty()} took $taken pictures and gave none: a new one, and one for each ${if (overSize) "change of the picture's size" else "channel"} from now on")
        main.removeCallbacks(retryRunnable)
        reconnector.reset()
        rebuildAndResume()
    }

    /** The second player starts such a stream (report 874); the usual one would only begin again and again. */
    private fun soundTooFarBehind(p: ExoPlayer) {
        val sound = p.audioDecoderCounters?.also { it.ensureUpdated() } ?: return
        if (mpvTried || !settings.secondPlayer || !secondPlayerFits() || !soundFarBehind(sound.renderedOutputBufferCount, sound.skippedOutputBufferCount, p.totalBufferedDuration)) return
        val counts = decoderCounts(p)
        if (startMpv("the stream's sound is far behind its picture")) app.tiviate.data.EventLog.note("Player", "The usual player can't start it: $counts")
    }

    /** The video decoder was given pictures and none came out. */
    private fun gaveNoPicture(): Boolean = player.videoDecoderCounters?.let {
        it.ensureUpdated()
        it.queuedInputBufferCount > 0 && it.renderedOutputBufferCount + it.droppedBufferCount + it.skippedOutputBufferCount == 0
    } == true

    private fun joinsFields(key: String) = settings.ts.wholePictures && (settings.ts.joinFields || joinAllFields || key in fieldsTogether)
    /** [joinsFields] of what plays now, for the playback thread. */
    @Volatile private var fieldsJoined = false

    /** The picture may go to the decoder in two halves that could go together: interlaced H.264 in MPEG-TS, HLS or not. */
    private fun fieldsApart(key: String, video: Format) = settings.ts.wholePictures && !joinsFields(key) && request?.drm == null &&
        video.containerMimeType == MimeTypes.VIDEO_MP2T && interlacedH264(video)

    private fun jerkCured(cure: JerkCure) {
        jerkCure = null
        val fields = cure.fields && SentPictures.fields
        if (fields) {
            joinAllFields = true
            decoderPrefs.edit().putBoolean("join_fields", true).apply()
        } else if (cure.newDecoder) decoderEachChannel = true
        else return
        app.tiviate.data.EventLog.note("Player", "The picture is steady now: ${if (fields) "both fields of a picture go to the decoder together" else "a new decoder for each channel"} from now on")
    }

    /**
     * At start. The device restarted while a channel started: that goes into the log, which lost its last lines. True the second
     * time within an hour, once: a video decoder does that, so the software one is to take over ([RestartGuard]).
     */
    fun restartedTwice(): Boolean {
        val what = restartGuard.restartedDuring() ?: return false
        val now = System.currentTimeMillis()
        val again = now - decoderPrefs.getLong("restarted_at", 0) in 0..RestartGuard.AGAIN_MS && !decoderPrefs.getBoolean("restart_cure", false)
        decoderPrefs.edit().putLong("restarted_at", now).putBoolean("restart_cure", again || decoderPrefs.getBoolean("restart_cure", false)).commit()
        app.tiviate.data.EventLog.problem("Player", "The device restarted while a channel started ($what)" + if (again) ", again: the software video decoder from now on" else "")
        return again
    }

    private fun learnNewDecoderForSize() {
        newDecoderForSize = true
        decoderPrefs.edit().putBoolean("new_for_size", true).apply()
    }

    /** The channel playing now when its stream is HLS (read by [stuckWithData]). */
    private var hlsChannelKey: String? = null

    // ---- The second player (libmpv) ----
    // When Media3 gives up on a picture or format problem, the same link plays with mpv on the same surface, once per tune;
    // then, as before, the provider's other servers and the channel's copies. A refusal or a network failure skips it (mpv
    // would meet the same answer). Settings → Playback switches the automatic step off; Options → Player picks one by hand.
    private var mpvPlayer: MpvPlayer? = null
    private val mpv: MpvPlayer get() = mpvPlayer ?: MpvPlayer(context).also { it.listener = mpvListener; mpvPlayer = it }
    private var mpvActive = false
    /** This tune went to the second player already: never back and forth. */
    private var mpvTried = false
    private var mpvRestarts = 0
    /** Channels the second player rescued this run start on it next time (until Tiviate starts again). */
    private val mpvLearned = HashSet<String>()
    /** Options → Player and Stats: the second player plays the channel now. */
    val onSecondPlayer: Boolean get() = mpvActive
    private val frozenPicture = FrozenPictureWatch()
    private val jerking = JerkWatch()

    /** The video decoder gave its pictures out of order: the device's next decoder (its other hardware one, then software). */
    private fun decoderOutOfOrder() {
        val name = videoDecoderName ?: return
        val key = request?.channelKey ?: return
        val avoided = avoidedDecoders[key].orEmpty()
        if (settings.useTunneling || name in avoided) return
        if (SentPictures.timesAreWrong) {
            app.tiviate.data.EventLog.note("Player", "Pictures came out of order from $name, but the stream's own times are wrong: the decoder stays")
            return
        }
        // GitHub #170: the decoder was given a picture's two fields one by one. Before it is given up, it gets them
        // together (interlaced H.264 on plain TS links only: elsewhere there are no fields to join, reports 512, 527, 529).
        val now = SystemClock.elapsedRealtime()
        if (SentPictures.fields && !joinsFields(key)) {
            fieldsTogether += key
            freshForOrder[key] = now
            app.tiviate.data.EventLog.note("Player", "The video decoder $name gave its pictures out of order (the picture stuttered): both fields of a picture go to it together on this channel")
            rebuildAndResume()
            return
        }
        // Reports 506, 513: the pictures are put in order after the decoder, which stays. Another one only when that doesn't do.
        // Reports 681, 682, 698 (MediaTek): so far out of order that the most was kept back, nearly every picture then came
        // too late. Such a decoder is started afresh (682 had played well for minutes, 706 for hours), and only when that didn't
        // last a minute, the next one takes over.
        val kept = outOfOrder.places
        val tooFar = kept >= OutOfOrderWatch.MAX_PLACES
        if (tooFar && freshForOrder[key]?.let { now - it < 60_000 } != true) {
            freshForOrder[key] = now
            app.tiviate.data.EventLog.note("Player", "The video decoder $name gave its pictures $kept or more places too late (the picture stuttered): started afresh")
            rebuildAndResume()
            return
        }
        if (kept > keptForOrder && !tooFar && key !in jerkedInOrder) {
            putInOrder[key] = kept
            keptForOrder = kept
            outOfOrder.reset()
            app.tiviate.data.EventLog.note("Player", "The video decoder $name gave its pictures up to $kept places too late (the picture stuttered): put in order from now on for this channel")
            return
        }
        if (softwareTooSlowFor(key)) {
            app.tiviate.data.EventLog.note("Player", "The video decoder $name gave its pictures out of order, and stays: the software one is too slow for this channel")
            return
        }
        avoidedDecoders[key] = avoided + name
        avoidedNow = avoided + name
        val message = "The video decoder $name gave its pictures out of order (the picture stuttered): the next decoder for this channel"
        // Reported only when the decoder before it did the same: the first change is the cure (report 529).
        if (avoided.isEmpty()) app.tiviate.data.EventLog.note("Player", message) else app.tiviate.data.EventLog.problem("Player", message)
        rebuildAndResume()
    }

    private fun screenRate(): Float? = runCatching {
        (context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate
    }.getOrNull()

    private var refreshNs = 0L
    private var refreshAskedMs = 0L

    /** How long the screen shows one refresh, asked once a second ("Match refresh rate" changes it); 0 when it doesn't say. Playback thread. */
    private fun screenRefreshNs(): Long {
        val now = SystemClock.elapsedRealtime()
        if (refreshAskedMs == 0L || now - refreshAskedMs >= 1_000) {
            refreshAskedMs = now
            refreshNs = screenRate()?.takeIf { it >= 20f }?.let { (1_000_000_000 / it).toLong() } ?: 0
        }
        return refreshNs
    }

    /**
     * For the log, when a channel that played is left: the pictures its decoder was given, how many were shown and how
     * many came too late, and the video's rate against the screen's. A picture that jerks shows here and nowhere else.
     */
    private fun playedNote(p: ExoPlayer, playedMs: Long): String? {
        val c = p.videoDecoderCounters ?: return null
        c.ensureUpdated()
        fun rate(f: Float) = String.format(java.util.Locale.ROOT, "%.2f", f)
        val screen = screenRate()
        val rates = listOfNotNull(_state.value.frameRate?.let { "${rate(it)} fps" }, screen?.let { "screen ${rate(it)} Hz" }).joinToString(", ")
        return "Watched ${playedMs / 1000} s: pictures ${c.queuedInputBufferCount} in, ${c.renderedOutputBufferCount} shown, " +
            "${c.droppedBufferCount} late (${c.maxConsecutiveDroppedBufferCount} in a row, ${c.droppedToKeyframeCount} jumps to a keyframe, " +
            "${c.droppedInputBufferCount} never decoded), ${c.skippedOutputBufferCount} skipped" +
            (if (keptForOrder > 0) ", put in order ($keptForOrder)" else "") +
            (if (rates.isEmpty()) "" else "; $rates") + (videoDecoderName?.let { "; $it" } ?: "")
    }

    /** For tests: the inputs the video decoder was given and the pictures shown, since the stream last started. */
    @androidx.annotation.VisibleForTesting
    fun pictureCounts(): Pair<Int, Int>? = player.videoDecoderCounters?.let { it.ensureUpdated(); it.queuedInputBufferCount to it.renderedOutputBufferCount }

    /** For tests: the video decoders made for the stream playing now; 0 when the last channel's was handed on. */
    @androidx.annotation.VisibleForTesting
    fun videoDecodersMade(): Int = player.videoDecoderCounters?.also { it.ensureUpdated() }?.decoderInitCount ?: 0

    /** For the log: how much each decoder took in and gave out, which shows which one a stall is in (report 318). */
    private fun decoderCounts(p: ExoPlayer): String {
        fun of(name: String, c: androidx.media3.exoplayer.DecoderCounters?) =
            c?.let { it.ensureUpdated(); "$name ${it.queuedInputBufferCount} in, ${it.renderedOutputBufferCount} out, ${it.droppedBufferCount} late, ${it.skippedOutputBufferCount} skipped" } ?: "$name no decoder"
        return of("picture", p.videoDecoderCounters) + ", " + of("sound", p.audioDecoderCounters)
    }

    /**
     * Report 318 (Galaxy S25 Ultra, FHD channels with Dolby sound): "Stuck loading" with 13 s of the stream downloaded, so
     * it isn't the network: a decoder isn't taking the data. The one stuck gives way to the software one, for this run of
     * the app, as after a frozen picture or a failed sound decoder. False when no decoder is stuck (the stream then only
     * starts again) or nothing is left to try.
     */
    private fun stuckWithData(p: ExoPlayer): Boolean {
        val video = p.videoDecoderCounters?.also { it.ensureUpdated() }
        val sound = p.audioDecoderCounters?.also { it.ensureUpdated() }
        // A decoder that was given nothing ("picture 0 in") isn't the one stuck: another decoder can't help (GitHub #221).
        val pictureNoInput = p.videoFormat != null && video != null && video.queuedInputBufferCount == 0
        val hlsKey = hlsChannelKey
        val stuck = stuckDecoder(
            // Pictures left out as late came out of the decoder too: it is slow, not stuck.
            pictureIn = video?.queuedInputBufferCount ?: 0, pictureOut = video?.let { it.renderedOutputBufferCount + it.droppedBufferCount } ?: 0,
            soundIn = sound?.queuedInputBufferCount ?: 0, soundOut = sound?.renderedOutputBufferCount ?: 0,
            deviceSound = p.audioFormat?.sampleMimeType in DEVICE_DECODED_SOUND && !softwareAudio && !settings.preferSoftwareAudio && audioDecoderName?.startsWith("ffmpeg") != true,
        )
        when {
            pictureNoInput && hlsKey != null && noteNonIdr(hlsKey) ->
                app.tiviate.data.EventLog.note("Player", "Stuck with the stream downloaded and no picture reaching the decoder: the stream's I-frames count as keyframes for this channel")
            stuck == StuckDecoder.SOUND && !softwareAudio && !settings.preferSoftwareAudio && audioDecoderName?.startsWith("ffmpeg") != true -> {
                softwareAudio = true
                app.tiviate.data.EventLog.note("Player", "Stuck with the stream downloaded: TVphile's own sound decoder (${p.audioFormat?.sampleMimeType}) from now on")
            }
            // Report 717: kept from a channel with another picture size, it took 1123 pictures and gave one.
            stuck == StuckDecoder.PICTURE && videoDecoderKept && request?.channelKey?.let(newDecoderChannels::add) == true -> {
                surfaceHeld = true
                app.tiviate.data.EventLog.note("Player", "Stuck with the stream downloaded and no pictures out of the decoder kept from the channel before: a new one for this channel (${decoderCounts(p)})")
            }
            stuck == StuckDecoder.PICTURE && !softwareVideo && !settings.preferSoftwareDecoder && !settings.useTunneling &&
                !isSoftwareDecoder(videoDecoderName) && !softwareTooSlowFor(request?.channelKey) -> {
                softwareVideo = true
                request?.channelKey?.let(softwareVideoChannels::add)
                surfaceHeld = true // the stuck decoder may not let go of it in time (report 645)
                app.tiviate.data.EventLog.note("Player", "Stuck with the stream downloaded and no pictures out: software video decoder for this channel")
            }
            else -> {
                // Once for a stall, not at every retry of it.
                if (stuck != null && reconnector.attempt == 1) app.tiviate.data.EventLog.problem("Player", "Stuck with the stream downloaded in the ${stuck.name.lowercase()} decoder, and no other decoder left to try; ${decoderCounts(p)}")
                return false
            }
        }
        rebuildAndResume()
        return true
    }

    /** A new player with the decoders chosen now, carrying on where the stream was. */
    private fun rebuildAndResume() {
        replacePlayer()
        startCurrent(keepPlace = true)
    }

    /** Reports 278, 279, 330: a list read as one stream failed or stalled before it played: once, the usual HLS player instead. */
    private fun leaveAllAudioPath(r: Request, why: String): Boolean {
        if (!allAudioPath || r.played) return false
        rememberAllAudioFailed(r.channelKey)
        app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)}: every sound track failed (${app.tiviate.data.Logs.clean(why).take(160)}); the usual HLS player instead")
        main.removeCallbacks(retryRunnable)
        reconnector.reset()
        _state.update { it.copy(retrying = 0, notice = null) }
        if (gaveNoPicture()) rebuildBeforeStart = true // not with the same stuck decoder (report 647)
        startCurrent()
        return true
    }

    private fun handleError(error: PlaybackException) {
        val r = request ?: return
        // Before anything is concluded about the channel: see [showPlayer]. Another decoder, link or player can't help on a
        // surface that is still held, and "every sound track" was given up on for the channel (report 654).
        if (videoDecoderFailed(error) && !layerRenewed) {
            layerRenewed = true
            surfaceHeld = true
            app.tiviate.data.EventLog.note("Player", "The video decoder couldn't start (${error.cause?.message?.take(160)}): once more on a new surface")
            rebuildAndResume()
            return
        }
        // Nor when the decoder kept from the channel before breaks on this one's first pictures (see [newDecoderForSize]): it was
        // taken for "every sound track failed", or the channel went to another link.
        if (videoDecoderBroke(error) && !layerRenewed && (keptOverSize || !r.played) && decodersNoted.none { it.startsWith("video ") }) {
            layerRenewed = true
            if (keptOverSize) learnNewDecoderForSize()
            app.tiviate.data.EventLog.note("Player", "The video decoder kept from the channel before broke (${generateSequence<Throwable>(error) { it.cause }.last().message?.take(160)}${if (keptOverSize) ", another picture size" else ""}): a new one")
            rebuildAndResume()
            return
        }
        if (leaveAllAudioPath(r, generateSequence<Throwable>(error) { it.cause }.last().let { it.message ?: it.javaClass.simpleName })) return
        // A portal's link refused before it played (report 305: create_link's answered 404 every time): the channel's own
        // link, or back to create_link's, once each.
        val refused = httpStatus(error)
        if (refused != null && refused in 400..499) app.tiviate.data.stalker.StalkerLinks.link(r.url)?.let { app.tiviate.data.stalker.StalkerLinks.refused += it.playlistId }
        if (!r.played && refused != null && refused in 400..599 && r.url.startsWith(app.tiviate.data.stalker.StalkerLinks.SCHEME + "://") &&
            app.tiviate.data.stalker.StalkerLinks.failed(r.url)
        ) {
            app.tiviate.data.EventLog.note("Stalker", "the link failed (HTTP $refused): trying the other one")
            startCurrent(keepPlace = true)
            return
        }
        when {
            damagedSound(error) && r.drm == null && damagedSoundChannels.add(r.channelKey) -> {
                soundDamaged = true
                app.tiviate.data.EventLog.note("Player", "The channel's sound comes damaged (${generateSequence<Throwable>(error) { it.cause }.last().message}): what can't be read is left out")
                rebuildAndResume()
                return
            }
            // Report 645: the software decoder this channel was given doesn't start here: the device's own again, a new one.
            videoDecoderFailed(error) && softwareVideo -> {
                softwareTooSlow += r.channelKey
                softwareVideoChannels -= r.channelKey
                newDecoderChannels += r.channelKey
                softwareVideo = false
                app.tiviate.data.EventLog.note("Player", "The software video decoder doesn't start on this device: the device's own again for this channel")
                rebuildAndResume()
                return
            }
            audioDecoderFailed(error) && !softwareAudio && !settings.preferSoftwareAudio -> {
                // GitHub #88 (Fire TV Stick 4K Max): MPEG Layer 2 sound that the box's decoder can't take. The same
                // channel again with the software decoder, as "Prefer software audio decoder" would.
                softwareAudio = true
                app.tiviate.data.EventLog.note("Player", "Sound decoder failed (${(error as androidx.media3.exoplayer.ExoPlaybackException).rendererFormat?.sampleMimeType}): software audio from now on")
                rebuildAndResume()
                return
            }
            // Report 293 (a channel's AAC sound declared 0 channels): neither the box's decoder nor FFmpeg takes it, and the
            // whole channel failed. The picture plays without the sound, and the viewer is told.
            audioDecoderFailed(error) && !soundOff -> {
                soundOff = true
                app.tiviate.data.EventLog.note("Player", "No decoder takes this sound (${(error as androidx.media3.exoplayer.ExoPlaybackException).rendererFormat?.let { "${it.sampleMimeType}, ${it.channelCount} channels" }}): playing without it")
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
                onNotice?.invoke("This channel's sound can't be played on this device: playing without it")
                startCurrent(keepPlace = true)
                return
            }
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            // Raima (TOX3, report #166): the HLS playlist describes other tracks than the stream carries, so the player
            // can't match them. Read the stream itself (as for a playlist that lists no sound), before any other link
            // form: the .ts form of these links is refused (403), which then blamed the provider.
            hlsTracksMismatch(error) && hlsReadStream != r.url && r.drm == null &&
                player.currentMediaItem?.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8 -> {
                hlsReadStream = r.url
                app.tiviate.data.EventLog.note("Player", "The playlist's tracks don't match the stream: reading the stream itself")
                startCurrent(keepPlace = true)
                return
            }
            // GitHub #230: a link ending in .mpd that answers with an HLS list.
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED && r.forcedMime == null && !r.played && r.drm == null &&
                player.currentMediaItem?.localConfiguration?.mimeType == MimeTypes.APPLICATION_MPD &&
                generateSequence<Throwable>(error) { it.cause }.any { "#EXTM3U" in it.message.orEmpty() } -> {
                app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)}: called DASH, but an HLS list")
                request = r.copy(forcedMime = MimeTypes.APPLICATION_M3U8)
                startCurrent()
                return
            }
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED && r.forcedMime == null && !r.played -> {
                // URL without an extension that is actually HLS: retry once as HLS. Logged: when the HLS try failed too, only
                // "does not start with #EXTM3U" was left in the log, not why the stream itself wasn't read (GitHub #174).
                app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)}: not a stream the player reads (${generateSequence<Throwable>(error) { it.cause }.last().message?.take(160)}); trying it as an HLS list")
                request = r.copy(forcedMime = MimeTypes.APPLICATION_M3U8)
                startCurrent()
                return
            }
            // GitHub #174 (zzq12345, Phoenix TV): some servers answer a User-Agent with "ExoPlayerLib" in it with a page asking
            // for their own app instead of the stream. Read neither as a stream nor as an HLS list: once more without it.
            // shortcut: nothing remembers it, each tune asks three times (a second or two); remember the host if it's common.
            r.forcedMime == MimeTypes.APPLICATION_M3U8 && !r.played && !r.plainAgent && unreadable(error) && EXO_AGENT.containsMatchIn(r.userAgent) -> {
                app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)}: not an HLS list either (${error.errorCodeName}); once more without \"ExoPlayerLib\" in the User-Agent")
                request = r.copy(forcedMime = null, userAgent = EXO_AGENT.replace(r.userAgent, "").trim(), plainAgent = true)
                startCurrent()
                return
            }
        }
        val status = httpStatus(error)
        val issue = PlaybackIssue.classify(status, error.errorCode, played = r.played)
        // The server doesn't know this link: the next form of it.
        val next = r.alternatives.firstOrNull()
        if (next != null && !r.played && StreamFallback.nextFormWorthTrying(issue)) {
            app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)} failed (${status?.let { "HTTP $it" } ?: error.errorCodeName}); next: ${app.tiviate.data.Logs.archiveForm(next)}")
            request = r.copy(url = next, originalUrl = next, forcedMime = null, alternatives = r.alternatives.drop(1))
            startCurrent()
            return
        }
        // A catch-up link is built from the playlist's own catchup template: swapping the extension
        // produces a URL the provider never promised. On Huawei UWP archives the .ts form of a playseek
        // link 404s unconditionally, so when such a link hiccuped mid-playback the swap abandoned the
        // working stream for a dead one and the reconnect loop kept hitting 404.
        val other = if (r.url.contains("playseek=", ignoreCase = true)) null else StreamFallback.otherFormat(r.url)
        if (other != null && !r.played && StreamFallback.worthTrying(issue, r.triedOtherFormat)) {
            // Logged here too: a report showed only the other form's failure, never why the channel's own link failed.
            app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)} failed (${status?.let { "HTTP $it" } ?: error.errorCodeName}); trying ${app.tiviate.data.Logs.archiveForm(other)}")
            request = r.copy(url = other, forcedMime = null, triedOtherFormat = true)
            workingUrl[r.channelKey] = other // kept only if it plays (cleared below on a second failure)
            startCurrent()
            return
        }
        if (r.triedOtherFormat && !r.played) {
            // The other format failed too: reconnect attempts (and "Try again") use the channel's own link.
            workingUrl.remove(r.channelKey)
            request = r.copy(url = r.originalUrl, forcedMime = null)
        }
        // The deepest cause says where it failed ("Failed to connect to host:port"): a report alone showed no more than the code.
        // No message: the full class name and where it was thrown, which a shrunk build's mapping can look up ("l" alone, in
        // reports 239–289, and a bare IllegalArgumentException starting films, report 280, couldn't be).
        // Report 324: shrinking gave Media3's "stuck list" the name of an unrelated class; these say what happened in words.
        val cause = generateSequence(error.cause) { it.cause }.lastOrNull()?.let {
            " — " + when (it) {
                is androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker.PlaylistStuckException -> "the live list stopped updating"
                is androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker.PlaylistResetException -> "the live list started over"
                else -> app.tiviate.data.Logs.clean(it.message ?: "${it.javaClass.name} at ${it.stackTrace.firstOrNull()}")
            }
        }.orEmpty()
        val what = "${app.tiviate.data.Logs.archiveForm(r.url)}: ${status?.let { "HTTP $it" } ?: error.errorCodeName} (${issue.name}), played=${r.played}$cause"
        // A stream Tiviate can't decode is Tiviate's to fix; dead channels and busy accounts are the provider's.
        // Nor a picture larger than any of the device's decoders takes (report 558: 4K H.264 on a small box).
        val beyondDevice = player.currentTracks.groups.any { g -> g.type == C.TRACK_TYPE_VIDEO && (0 until g.length).any { g.getTrackSupport(it) == C.FORMAT_EXCEEDS_CAPABILITIES } }
        if (issue == PlaybackIssue.UNSUPPORTED_FORMAT && !beyondDevice) app.tiviate.data.EventLog.problem("Player", what) else app.tiviate.data.EventLog.note("Player", what)
        reconnector.onIssue(issue, status?.let { "HTTP $it" } ?: error.errorCodeName, played = r.played)
    }

    override fun togglePause() {
        if (request == null) return
        if (mpvActive) {
            val paused = !_state.value.isPaused
            mpvPlayer?.setPaused(paused)
            _state.update { it.copy(isPaused = paused) }
            return
        }
        val paused = pausedAtMs
        if (paused == null) {
            player.pause()
            pausedAtMs = SystemClock.elapsedRealtime()
            rewound = true // live TV picks up from here, behind the live picture
            _state.update { it.copy(isPaused = true) }
        } else {
            pausedAtMs = null
            _state.update { it.copy(isPaused = false) }
            when {
                isFilm() -> player.play() // a paused film carries on from the same place
                // Long pauses on live streams: rejoin the live edge with a fresh connection.
                SystemClock.elapsedRealtime() - paused > LIVE_REJOIN_MS -> { rewound = false; startCurrent() }
                else -> player.play()
            }
        }
    }

    /** A resync changed the playing channel's link (e.g. a rotated token): later reconnects use it. */
    fun updateUrl(channelKey: String, url: String) {
        val r = request ?: return
        if (r.channelKey != channelKey || r.originalUrl == url) return
        // Playing on the other format: follow the new link in that same format.
        val onFallback = r.url != r.originalUrl
        request = r.copy(url = if (onFallback) StreamFallback.otherFormat(url) ?: url else url, originalUrl = url, forcedMime = null)
    }

    /** Leaves a pause and rejoins the live edge with a fresh connection. */
    fun goLive() {
        if (request == null) return
        if (mpvActive) { if (_state.value.isPaused) togglePause(); return }
        pausedAtMs = null
        rewound = false
        _state.update { it.copy(isPaused = false) }
        startCurrent()
    }

    override fun retryNow() {
        // "Try again" starts over from the best known link, with format guessing allowed again (and the second player after it).
        leaveMpv()
        layerRenewed = false
        mpvTried = false
        mpvRestarts = 0
        request = request?.let { r ->
            r.copy(url = workingUrl[r.channelKey] ?: r.originalUrl, forcedMime = null, triedOtherFormat = false, played = false)
        }
        reconnector.reset()
        _state.update { it.copy(error = null, issue = null, issueDetail = null, isBuffering = true) }
        startCurrent(keepPlace = true)
    }

    /**
     * The archived programme playing (start, stop), or null for live TV. Some providers hand catch-up as a
     * list the player reads as live — the duration it reports then covers the last few segments — so the
     * programme's own span is what the bar measures against.
     */
    @Volatile var archiveSpan: Pair<Long, Long>? = null

    /** The channel's live link while an archive plays: an archive form that is this link plus a query can be ignored. */
    @Volatile var archiveLive: String? = null

    /**
     * The same archive from a later start (epoch ms), as the caller's list of forms: a stream that can't seek (an Xtream or
     * Flussonic .ts archive) reopens at the place instead, since Media3 sends a seek in it back to its start (GitHub #105).
     */
    @Volatile var archiveFrom: ((startMs: Long) -> List<String>)? = null

    /**
     * Discussion #184: the archive playing is the programme on air, from its start, so its links end at "now": jumps stop
     * short of now, and a link that ends well behind now goes on from there (else the caller plays the channel live).
     */
    @Volatile var archiveToNow = false

    /** How far into the programme the archive link playing starts (it was reopened there). */
    private var archiveOffsetMs = 0L

    /** The archive playing can't seek (its timeline says so): jumps and reconnects reopen it at the place. */
    private var archiveUnseekable = false

    /**
     * Report 325: the archive comes as a live-style list that holds only what has played so far of a timeshift from the
     * programme (?utc=, EDEM-style servers): a jump past its end reopens the link there, as for a stream that can't seek.
     */
    private var archiveGrowing = false

    private fun noteArchiveSeekable(timeline: androidx.media3.common.Timeline) {
        if (archiveSpan == null || archiveUnseekable || timeline.isEmpty) return
        val w = timeline.getWindow(player.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1), androidx.media3.common.Timeline.Window())
        if (w.isPlaceholder) return
        if (w.isLive && w.isSeekable) {
            if (!archiveGrowing) app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(request?.url.orEmpty())} is a growing list: a jump past its end reopens the archive there")
            archiveGrowing = true
            return
        }
        if (w.isSeekable) return
        archiveUnseekable = true
        app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(request?.url.orEmpty())} can't seek: a jump reopens the archive at that place")
    }

    /**
     * The archive link of the form playing now, from [targetMs] into the programme; null when there's no list to make it from.
     * [forwardFromMs]: a jump forward from there, which must not land back before it.
     */
    private fun archiveLinkAt(r: Request, targetMs: Long, forwardFromMs: Long? = null): Request? {
        val span = archiveSpan ?: return null
        val from = archiveFrom ?: return null
        fun form(startMs: Long) = runCatching { from(startMs) }.getOrNull()?.let { sameArchiveForm(it, r.alternatives.size) }
        var start = archiveReopenStart(span.first, span.second, targetMs, minutes = false, forwardFromMs)
        var link = form(start) ?: return null
        if (MINUTE_ARCHIVE.containsMatchIn(link)) {
            start = archiveReopenStart(span.first, span.second, targetMs, minutes = true, forwardFromMs)
            link = form(start) ?: return null
        }
        val url = if (r.url != r.originalUrl) StreamFallback.otherFormat(link) ?: link else link
        archiveOffsetMs = start - span.first
        app.tiviate.data.EventLog.note("Player", "Archive reopened ${archiveOffsetMs / 1000}s in: ${app.tiviate.data.Logs.archiveForm(url)}")
        return r.copy(url = url, originalUrl = link, archiveChecked = true)
    }

    /**
     * How far the archive link playing has got from where it starts: a live-style list that slides on (a timeshift) counts
     * from its first piece, not from where its window starts now; any other link is its own position.
     */
    private fun archiveLinkPositionMs(p: Player): Long {
        val t = p.currentTimeline
        if (t.isEmpty) return p.currentPosition
        val w = t.getWindow(p.currentMediaItemIndex.coerceIn(0, t.windowCount - 1), androidx.media3.common.Timeline.Window())
        return (if (w.isPlaceholder) 0 else w.positionInFirstPeriodMs.coerceAtLeast(0)) + p.currentPosition
    }

    /** Discussion #184: a link of the programme on air ended well behind "now": the archive reopens there for the next stretch. */
    private fun archiveGoesOnToNow(): Boolean {
        val r = request ?: return false
        val span = archiveSpan?.takeIf { archiveToNow } ?: return false
        val reached = archiveOffsetMs + archiveLinkPositionMs(player)
        if (!archiveGoesOn(span.first, span.second, archiveOffsetMs, reached, System.currentTimeMillis())) return false
        request = archiveLinkAt(r, reached) ?: return false
        reconnector.reset()
        startCurrent()
        return true
    }

    /**
     * #105 (Denio-7): the archive link that plays, from the programme's start (a link reopened later in the programme is
     * made again from its start), for recording the programme; null while no archive plays.
     */
    fun archiveLinkFromStart(): String? {
        val r = request ?: return null
        val span = archiveSpan ?: return null
        if (archiveOffsetMs == 0L && !archiveToNow) return r.url // (a link of the programme on air ends where "now" was)
        val link = archiveFrom?.let { runCatching { it(span.first) }.getOrNull() }?.let { sameArchiveForm(it, r.alternatives.size) } ?: return null
        return if (r.url != r.originalUrl) StreamFallback.otherFormat(link) ?: link else link
    }

    /** A jump waiting to reopen the archive (held arrows send several): where it lands, and where the first one began. */
    private var reopenAt: Pair<Long, Long>? = null

    private val reopenRunnable = Runnable {
        val (target, began) = reopenAt ?: return@Runnable
        reopenAt = null
        val moved = request?.let { archiveLinkAt(it, target, began.takeIf { target > it }) } ?: return@Runnable
        request = moved
        reconnector.reset()
        _state.update { it.copy(isBuffering = true, error = null, issue = null, issueDetail = null) }
        startCurrent()
    }

    /** The server answered every archive link with live TV (GitHub #31): the caller plays the channel live and says so. */
    var onArchiveIgnored: (() -> Unit)? = null

    /** A short message for the viewer (the caller shows it), such as a channel playing without its sound. */
    var onNotice: ((String) -> Unit)? = null

    /** This channel's sound can't be decoded by any decoder (report 293: AAC with 0 channels): it plays without it. */
    private var soundOff = false

    /**
     * Once an archive link's window is known (its timeline arrived): did the server ignore the archive query? Then the
     * next form, or the caller takes over. Checked once per link: a growing list (EDEM) changes its window all the time.
     */
    private fun checkArchiveWindow(timeline: androidx.media3.common.Timeline) {
        val r = request ?: return
        val span = archiveSpan ?: return
        if (r.archiveChecked || timeline.isEmpty) return
        val window = timeline.getWindow(player.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1), androidx.media3.common.Timeline.Window())
        if (window.durationMs == C.TIME_UNSET || window.durationMs <= 0) return // not known yet: the next update
        request = r.copy(archiveChecked = true)
        val now = System.currentTimeMillis()
        val form = app.tiviate.data.Logs.archiveForm(r.url)
        val list = archiveListNote(window.isLive, window.durationMs, window.windowStartTimeMs, span.first, now)
        // The programme on air was asked for up to "now" (discussion #184): a list that long is the archive, not a cut-off one.
        if (!archiveIgnored(r.url, archiveLive, window.isLive, window.durationMs, window.windowStartTimeMs, span.first, minOf(span.second, now), now)) {
            app.tiviate.data.EventLog.note("Player", "$form: playing as the archive ($list)")
            return
        }
        // No clock in the list: a timeshift server (?utc=, ?offset=&utcstart=) answers with a live-style list that starts at
        // the programme, and one that ignored the query with its live list (#31): the live list itself tells them apart.
        val live = archiveLive
        val hls = player.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest
        if (window.windowStartTimeMs == C.TIME_UNSET && hls != null && live != null) {
            val names = segmentNames(hls.mediaPlaylist.segments.map { it.url })
            val headers = r.headers + ("User-Agent" to r.userAgent)
            Thread {
                val liveNames = runCatching { liveSegmentNames(http, live, headers) }.getOrNull()
                main.post {
                    if (request?.url != r.url) return@post
                    when {
                        liveNames == null -> archiveIsLive(r, "$list; the live list didn't load to compare")
                        liveNames.none { it in names } -> app.tiviate.data.EventLog.note("Player", "$form: playing as the archive ($list, other segments than live TV: a timeshift from the programme)")
                        else -> archiveIsLive(r, "$list, the same segments as live TV")
                    }
                }
            }.start()
            return
        }
        archiveIsLive(r, list)
    }

    /** The server ignored the archive link: the next form, or the caller plays the channel live. */
    private fun archiveIsLive(r: Request, why: String) {
        val next = r.alternatives.firstOrNull()
        app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)}: the server sent live TV, not the archive ($why)" + (next?.let { "; next: ${app.tiviate.data.Logs.archiveForm(it)}" } ?: ""))
        if (next != null) {
            request = r.copy(url = next, originalUrl = next, forcedMime = null, alternatives = r.alternatives.drop(1))
            startCurrent()
        } else {
            onArchiveIgnored?.invoke()
        }
    }

    override fun seekInfo(): SeekInfo? {
        if (mpvActive) return null // live channels only on the second player
        val p = player
        // An archive knows its own span before the player has parsed anything: the bar is there from the
        // first moment of the stretch, so it does not blink away between one stretch and the next.
        archiveSpan?.let { span ->
            val total = (span.second - span.first).coerceAtLeast(1L)
            val at = reopenAt?.first ?: (archiveOffsetMs + archiveLinkPositionMs(p))
            return SeekInfo(at.coerceIn(0, total), total, live = false)
        }
        if (request == null || !p.isCurrentMediaItemSeekable) return null
        val duration = p.duration
        if (duration == C.TIME_UNSET || duration <= 0) return null
        val live = p.isCurrentMediaItemLive
        // A live list's last few segments aren't worth a bar; Tiviate's own buffer (Rewind live TV) has one from the start.
        val ownBuffer = bufferedLocal != null && bufferedLink == request?.url
        if (live && duration < MIN_REWIND_MS && !ownBuffer) return null
        return SeekInfo(p.currentPosition.coerceIn(0, duration), duration, live, rewound = live && rewound)
    }

    /** The viewer paused live TV or moved back in it: the bar's Live button and Options → Back to live show. */
    private var rewound = false

    override fun seekTo(positionMs: Long) {
        if (mpvActive) return
        val info = seekInfo() ?: return
        // Discussion #184: in the programme on air, no nearer "now" than the archive may hold.
        val limit = archiveSpan?.takeIf { archiveToNow }?.let { onAirSeekLimit(it.first, System.currentTimeMillis()) } ?: info.durationMs
        val target = positionMs.coerceIn(0, minOf(info.durationMs, limit))
        // A held arrow seeks several times a second and keeps the player loading: each jump starts the "stuck loading"
        // time again, or a long rewind counts as a hung stream and reconnects.
        watchdog.reset()
        // GitHub #105 (RWKomov): something sends an archive back to its start seconds after a jump; the report names the caller.
        val caller = if (target < 1_000 && info.positionMs > 10_000) " from " + Throwable().stackTrace.drop(1).take(4).joinToString(" < ") { "${it.className}.${it.methodName}:${it.lineNumber}" } else ""
        if (archiveSpan != null) app.tiviate.data.EventLog.note("Player", "Archive seek ${info.positionMs / 1000}s → ${target / 1000}s of ${info.durationMs / 1000}s$caller")
        // The programme on air too: its link ends where "now" was, and a reopened one starts later than the programme.
        if (archiveSpan != null && (archiveUnseekable || archiveGrowing || archiveToNow) && archiveFrom != null && request != null) {
            // A growing list: within what it holds, an ordinary seek (its window counts from where it now starts).
            val w = player.currentTimeline.takeUnless { it.isEmpty }?.getWindow(player.currentMediaItemIndex, androidx.media3.common.Timeline.Window())
            val held = w?.takeIf { !it.isPlaceholder && it.durationMs != C.TIME_UNSET }?.let { it.positionInFirstPeriodMs.coerceAtLeast(0) to it.durationMs }
            val local = target - archiveOffsetMs
            if (!archiveUnseekable && reopenAt == null && held != null && local in held.first..(held.first + held.second - 3_000)) {
                player.seekTo(local - held.first)
                return
            }
            reopenAt = target to (reopenAt?.second ?: info.positionMs)
            main.removeCallbacks(reopenRunnable)
            main.postDelayed(reopenRunnable, REOPEN_WAIT_MS)
            return
        }
        // Forward into the live end of a rewind window: back to the live edge (going back always goes back, even in a short window).
        val toEdge = info.live && target >= info.durationMs - LIVE_EDGE_MS && target > info.positionMs
        if (info.live) rewound = !toEdge
        if (toEdge) player.seekToDefaultPosition() else player.seekTo(target)
    }

    override fun seekBy(deltaMs: Long) {
        if (mpvActive) return
        seekInfo()?.let { seekTo(it.positionMs + deltaMs) }
    }

    /**
     * Discussion #184: a speed other than 1× did nothing on some boxes. Sound passed through to the amplifier (on by
     * default) and tunnelled video play at 1× only, so for another speed the player is built again with the sound decoded
     * and no tunnelling; the next channel goes back to the viewer's settings.
     */
    private var speedChanged = false
    private var rebuildBeforeStart = false

    override fun setSpeed(speed: Float) {
        if (speed != 1f && !speedChanged && (settings.audioPassthrough || settings.tunneling)) {
            speedChanged = true
            app.tiviate.data.EventLog.note("Player", "Speed ${speed}×: sound decoded, no tunnelling, until the next channel")
            rebuildAndResume()
        }
        player.setPlaybackSpeed(speed)
    }

    override val speed: Float get() = player.playbackParameters.speed

    override fun setSubtitleOffsetMs(offsetMs: Int) {
        subtitleOffsetUs = offsetMs * 1_000L
    }

    override val subtitleOffsetMs: Int get() = (subtitleOffsetUs / 1_000L).toInt()

    override fun stop() {
        // Callers may arrive from a background coroutine (e.g. after a playlist sync): the player only runs on its own thread.
        if (Looper.myLooper() != player.applicationLooper) { main.post { stop() }; return }
        main.removeCallbacks(retryRunnable)
        main.removeCallbacks(reopenRunnable)
        restartGuard.steady()
        val film = request?.channelKey?.startsWith(VOD_KEY) == true
        val kind = if (mpvActive) null else player.videoFormat?.let(::hdrKind)
        // A film that doesn't say its colours (many don't) may still be HDR for the decoder.
        val hdr = kind != null || film && !mpvActive && (player.videoFormat?.colorInfo?.colorTransfer ?: Format.NO_VALUE) == Format.NO_VALUE
        leaveMpv() // also ends a wait for mpv's surface
        reopenAt = null
        request = null
        pausedAtMs = null
        handingOver = false
        player.stop()
        player.clearMediaItems()
        dropHeldPicture()
        _state.value = PlaybackState()
        dropBuffer()
        // GitHub #231: the layer kept the film's last HDR picture under the menus, and the TV stayed in Dolby Vision until the
        // app was closed. A new, empty layer lets it go back.
        if (hdr) { surfaceHeld = true; showPlayer() }
        if (film) app.tiviate.data.EventLog.note("Player", "Left the film (${kind ?: if (hdr) "colours not said" else "SDR"}): ${if (hdr) "new video layer" else "video layer kept"}")
    }

    override fun release() {
        main.removeCallbacksAndMessages(null)
        leaveMpv()
        mpvPlayer?.release()
        mpvPlayer = null
        liveBuffer?.clear()
        player.removeListener(listener)
        player.release()
    }

    override fun audioTracks(): List<TrackOption> = if (mpvActive) mpvOptions("audio") else options(C.TRACK_TYPE_AUDIO)
    override fun textTracks(): List<TrackOption> = if (mpvActive) mpvOptions("sub") else options(C.TRACK_TYPE_TEXT)
    override fun videoTracks(): List<TrackOption> = if (mpvActive) emptyList() else options(C.TRACK_TYPE_VIDEO)

    /** The second player's tracks; [TrackOption.groupIndex] carries mpv's track id. */
    private fun mpvOptions(type: String): List<TrackOption> = mpvPlayer?.tracks().orEmpty().filter { it.type == type }.mapIndexed { i, t ->
        val name = t.title ?: t.language?.let { Locale.forLanguageTag(it).displayLanguage.takeIf(String::isNotBlank) } ?: "Track ${i + 1}"
        val channels = when (t.channels) { 0 -> null; 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${t.channels} ch" }
        TrackOption(t.id, 0, listOfNotNull(name, t.codec?.uppercase(Locale.ROOT), channels.takeIf { type == "audio" }).joinToString(" · "), t.selected, t.language, "mpv:${t.id}")
    }

    override fun selectVideo(option: TrackOption?) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        } else {
            val (group, index) = findTrack(option, C.TRACK_TYPE_VIDEO) ?: return
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        }
        player.trackSelectionParameters = builder.build()
        restartIfTunneled()
    }

    /** True unless the viewer picked a fixed quality for this channel. */
    fun isAutoQuality(): Boolean = player.trackSelectionParameters.overrides.values.none { it.type == C.TRACK_TYPE_VIDEO }

    override fun stats(): PlaybackStats {
        if (mpvActive) return mpvPlayer?.stats() ?: PlaybackStats()
        val v = player.videoFormat
        val a = player.audioFormat
        return PlaybackStats(
            videoCodec = v?.let { codecName(it) },
            width = v?.width?.takeIf { it > 0 } ?: 0,
            height = v?.height?.takeIf { it > 0 } ?: 0,
            frameRate = v?.frameRate?.takeIf { it > 0 } ?: _state.value.frameRate,
            videoBitrate = v?.bitrate?.takeIf { it > 0 } ?: _state.value.bitrateKbps?.times(1000),
            audioCodec = a?.let { codecName(it) },
            audioChannels = a?.channelCount?.takeIf { it > 0 } ?: 0,
            sampleRate = a?.sampleRate?.takeIf { it > 0 } ?: 0,
            bufferedMs = player.totalBufferedDuration,
            droppedFrames = player.videoDecoderCounters?.droppedBufferCount ?: 0,
            bandwidthKbps = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(context).bitrateEstimate / 1000,
            engine = "Media3",
            decoder = videoDecoderName,
            hdr = v?.let(::hdrKind),
        )
    }

    /** The HDR kind the stream states (what reaches the screen depends on the TV); null for SDR or unsaid. */
    private fun hdrKind(f: Format): String? = when {
        f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || f.codecs?.substringBefore('.')?.lowercase(Locale.ROOT) in setOf("dvhe", "dvh1", "dvav", "dva1") -> "Dolby Vision"
        f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
        f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
        else -> null
    }

    private fun codecName(f: Format): String =
        (f.codecs?.substringBefore('.')?.takeIf { it.isNotBlank() } ?: f.sampleMimeType?.substringAfter('/') ?: "?").uppercase(Locale.ROOT)

    override fun selectAudio(option: TrackOption) {
        if (mpvActive) { mpvPlayer?.selectAudio(option.groupIndex); _state.update { it.copy(tracksVersion = it.tracksVersion + 1) }; return }
        request?.channelKey?.let { key -> TextPick(option.language, option.label, option.formatKey).let { audioPicks[key] = it; savePick(AUDIO_PICK, key, it) } }
        app.tiviate.data.EventLog.note("Player", "Audio picked: ${option.label}")
        applyAudio(option)
    }

    /**
     * GitHub #172 (351740531): the sound and subtitles picked on each channel are kept on this device, so they come back
     * after Tiviate restarts too. shortcut: never trimmed (one short line per channel picked); trim if it grows large.
     */
    private val pickStore = context.getSharedPreferences("track_picks", Context.MODE_PRIVATE)

    private fun savePick(kind: Char, key: String, pick: TextPick?) = pickStore.edit().putString("$kind$key", pick?.encode().orEmpty()).apply()

    /** GitHub #134 (zlxyc): the sound track picked on each channel, put back when it plays again. */
    private val audioPicks = HashMap<String, TextPick>().apply {
        pickStore.all.forEach { (k, v) -> if (k.firstOrNull() == AUDIO_PICK) TextPick.decode(v as? String)?.let { put(k.drop(1), it) } }
    }
    private var audioChecked = false

    /**
     * Report 410 (yufeilai666): a live stream lists its tracks anew now and then (a new period), and Media3 drops a choice
     * made on the old list: the subtitles picked went back to CC seconds later. Once the channel's pick was put back, it is
     * put back again on a new list that lost it. Not the sound with tunnelling on, where a sound change restarts the stream.
     */
    private fun keepPicks() {
        val key = request?.channelKey ?: return
        if (subtitlesChecked) textPicks[key]?.let { pick -> matchPick(pick, options(C.TRACK_TYPE_TEXT))?.takeIf { !it.selected }?.let(::applyText) }
        if (audioChecked && !settings.useTunneling) audioPicks[key]?.let { pick ->
            val match = matchPick(pick, options(C.TRACK_TYPE_AUDIO))?.takeIf { !it.selected } ?: return@let
            val (group, index) = findTrack(match, C.TRACK_TYPE_AUDIO) ?: return@let
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                .build()
        }
    }

    /** The track a pick stands for: the same format, else the same language and name, else the same language. */
    private fun matchPick(pick: TextPick, options: List<TrackOption>): TrackOption? =
        options.firstOrNull { pick.formatKey.isNotEmpty() && it.formatKey == pick.formatKey }
            ?: options.firstOrNull { it.language == pick.language && it.label == pick.label }
            ?: options.firstOrNull { pick.language != null && it.language == pick.language }

    /** The channel's own sound choice, if it has one; false lets the defaults (surround first, language) decide. */
    private fun restoreAudio(): Boolean {
        val pick = request?.channelKey?.let { audioPicks[it] } ?: return false
        val options = options(C.TRACK_TYPE_AUDIO)
        if (options.isEmpty()) return true // its tracks aren't listed yet: again when they are
        audioChecked = true
        val match = matchPick(pick, options)
        if (match != null && !match.selected) applyAudio(match)
        return true
    }

    private fun applyAudio(option: TrackOption) {
        val (group, index) = findTrack(option, C.TRACK_TYPE_AUDIO) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
        restartIfTunneled()
    }

    /**
     * Tunneled playback can't swap one track in place on many TV chips: playback broke until the channel was changed
     * (Reddit). The stream restarts where it was, keeping the track just chosen (a channel change is what clears it).
     */
    private fun restartIfTunneled() {
        if (settings.useTunneling && request != null) main.post { startCurrent(keepPlace = true) }
    }

    override fun selectText(option: TrackOption?) {
        if (mpvActive) { mpvPlayer?.selectSubtitle(option?.groupIndex); _state.update { it.copy(tracksVersion = it.tracksVersion + 1) }; return }
        request?.channelKey?.let { key -> option?.let { o -> TextPick(o.language, o.label, o.formatKey) }.let { textPicks[key] = it; savePick(TEXT_PICK, key, it) } }
        // A manual pick wins: the automatic choice must not replace it as more tracks arrive.
        subtitlesChecked = true
        applyText(option)
    }

    /** GitHub #126 (zlxyc): the subtitles picked on each channel (null = off), put back when it plays again. */
    private val textPicks = HashMap<String, TextPick?>().apply {
        pickStore.all.forEach { (k, v) -> if (k.firstOrNull() == TEXT_PICK) put(k.drop(1), TextPick.decode(v as? String)) }
    }

    /** A track picked by hand; stored as one line (an empty line: subtitles off). */
    internal data class TextPick(val language: String?, val label: String, val formatKey: String = "") {
        fun encode() = listOf(language.orEmpty(), label, formatKey).joinToString(SEP)

        companion object {
            private const val SEP = "\u001F"
            fun decode(line: String?): TextPick? = line?.takeIf { it.isNotEmpty() }?.split(SEP)?.takeIf { it.size == 3 }
                ?.let { (language, label, format) -> TextPick(language.ifEmpty { null }, label, format) }
        }
    }

    /** The channel's own subtitle choice, if it has one; false lets the defaults decide. */
    private fun restoreSubtitles(): Boolean {
        val key = request?.channelKey ?: return false
        if (!textPicks.containsKey(key)) return false
        val pick = textPicks[key]
        if (pick == null) {
            subtitlesChecked = true
            applyText(null)
            return true
        }
        // Its tracks may be listed a moment after the video's (a TS stream starts with a synthetic CC
        // track): wait for the picked one instead of giving up on the first list that has any text.
        // A language-less pick (closed captions) waits for its own track, not another undetermined one listed first.
        val match = matchPick(pick, options(C.TRACK_TYPE_TEXT)) ?: return true
        subtitlesChecked = true
        applyText(match)
        return true
    }

    private fun applyText(option: TrackOption?) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (option == null) {
            // Off is Off: a leftover override would come back the next time text is turned on.
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        } else {
            val (group, index) = findTrack(option, C.TRACK_TYPE_TEXT) ?: return
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        }
        player.trackSelectionParameters = builder.build()
    }

    override fun bindView(view: PlayerView) {
        val old = boundView
        boundView = view
        if (mpvActive) {
            // mpv draws on the new view (a screen rebuilt, the app back): Media3 stays off it and mpv follows the surface.
            (old?.videoSurfaceView as? android.view.SurfaceView)?.holder?.removeCallback(mpvSurface)
            view.player = null
            view.setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            val holder = (view.videoSurfaceView as? android.view.SurfaceView)?.holder ?: return
            holder.addCallback(mpvSurface)
            holder.surface?.takeIf { it.isValid }?.let { mpvSurface.surfaceCreated(holder) }
            return
        }
        view.player = player
        // A channel waiting for mpv's surface on the old view waits on this one (the app back on screen, report 480).
        val waiting = surfaceWaitReason ?: return
        cancelSurfaceWait()
        if (!startMpv(waiting)) startCurrent()
    }

    private fun options(type: Int): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        player.currentTracks.groups.forEachIndexed { gi, group ->
            if (group.type != type) return@forEachIndexed
            for (ti in 0 until group.length) {
                if (!group.isTrackSupported(ti)) continue
                val f = group.getTrackFormat(ti)
                val name = f.label ?: if (isClosedCaptions(f)) "CC" else f.language?.let { Locale.forLanguageTag(it).displayLanguage.takeIf(String::isNotBlank) } ?: "Track ${out.size + 1}"
                val label = when (type) {
                    C.TRACK_TYPE_AUDIO -> listOfNotNull(name, audioBadge(f)).joinToString(" · ")
                    C.TRACK_TYPE_VIDEO -> listOfNotNull(
                        "${f.width} × ${f.height}".takeIf { f.width > 0 && f.height > 0 },
                        f.bitrate.takeIf { it > 0 }?.let { "%.1f Mbps".format(Locale.ROOT, it / 1_000_000f) },
                    ).joinToString(" · ").ifBlank { "Track ${out.size + 1}" }
                    else -> name
                }
                out += TrackOption(gi, ti, label, group.isTrackSelected(ti), f.language, trackKey(f))
            }
        }
        return out
    }

    /**
     * Resolve a picker entry against the *current* tracks. The entry may be old
     * (the list was read when the dialog opened, and tracks come and go as a
     * live stream is parsed), so the positional index is only trusted when it
     * still points at the same format; otherwise the format is searched for.
     */
    private fun findTrack(option: TrackOption, type: Int): Pair<Tracks.Group, Int>? {
        val groups = player.currentTracks.groups
        val direct = groups.getOrNull(option.groupIndex)
        if (direct != null && direct.type == type && option.trackIndex < direct.length &&
            trackKey(direct.getTrackFormat(option.trackIndex)) == option.formatKey
        ) {
            return direct to option.trackIndex
        }
        for (group in groups) {
            if (group.type != type) continue
            for (index in 0 until group.length) {
                if (trackKey(group.getTrackFormat(index)) == option.formatKey) return group to index
            }
        }
        return null
    }

    private fun Tracks.selectedFormat(type: Int): Format? {
        for (group in groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) if (group.isTrackSelected(i)) return group.getTrackFormat(i)
        }
        return null
    }


    companion object {
        private const val LIVE_REJOIN_MS = 30_000L
        /** Live channels get a seek bar only when the provider keeps at least this much to rewind. */
        private const val MIN_REWIND_MS = 2 * 60_000L
        private const val LIVE_EDGE_MS = 10_000L
        /** Sound formats whose device decoders were seen to stall (report 318: Samsung's c2.dolby with Dolby Digital). */
        private val DEVICE_DECODED_SOUND = setOf(
            MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_AC4,
            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_MPEG_L2,
        )
        private const val SAMSUNG_CODEC = "c2.sec."
        /** Whether the FFmpeg extension in this build decodes MP2 (it falls back to the device's decoder when not). */
        private val FFMPEG_MP2: Boolean by lazy {
            runCatching { androidx.media3.decoder.ffmpeg.FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_MPEG_L2) }.getOrDefault(false)
        }
        private const val BUSY_NOTICE = "Your account is busy on another device — waiting for it to free up…"

        /** The still of the last picture: wide enough for a moment on a TV, 2 MB. */
        private const val HELD_WIDTH = 960
        /** A channel that takes longer shows the spinner alone: the old picture would look like the new channel. */
        private const val HELD_MS = 10_000L
        private const val HELD_TAIL_MS = 120L
        private const val HELD_RESIZE_MS = 450L

        /** How many times a tune the second player opens a live stream again after the server closed it. */
        private const val MPV_RESTARTS = 3
        /** How long mpv waits for the picture's surface before the usual player takes the channel (report 480). */
        private const val SURFACE_WAIT_MS = 3_000L

        private const val TS_PAYLOAD_READER_FLAGS =
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS

        // Closed captions ride inside the video, and IPTV streams seldom announce them: offer them anyway, as
        // ExoPlayer once did (Reddit, 5 Dec 2026). A channel without any shows nothing when they are chosen.
        private val TS_SUBTITLE_FORMATS = listOf(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).build())

        private val EXTRACTORS = DefaultExtractorsFactory()
            .setTsExtractorFlags(TS_PAYLOAD_READER_FLAGS)
            .setConstantBitrateSeekingEnabled(true)
            .setTsSubtitleFormats(TS_SUBTITLE_FORMATS)

        /** Plain MPEG-TS links get the same subtitle clock guard as HLS (see SubtitleClock.kt). */
        private val GUARDED_EXTRACTORS = SubtitleClockExtractorsFactory(EXTRACTORS, TS_PAYLOAD_READER_FLAGS, TS_SUBTITLE_FORMATS)

        fun audioBadge(f: Format): String? = listOfNotNull(audioCodec(f), audioChannels(f)).joinToString(" ").ifEmpty { null }

        fun audioCodec(f: Format): String? = when (f.sampleMimeType) {
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital+"
            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "DTS"
            MimeTypes.AUDIO_MPEG -> "MP3"
            MimeTypes.AUDIO_MPEG_L2 -> "MP2"
            MimeTypes.AUDIO_OPUS -> "Opus"
            else -> null
        }

        fun undecodedName(encoding: Int): String = when (encoding) {
            C.ENCODING_AC3 -> "Dolby Digital"
            C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC -> "Dolby Digital+"
            C.ENCODING_AC4 -> "AC-4"
            C.ENCODING_DTS, C.ENCODING_DTS_HD, C.ENCODING_DTS_UHD_P2 -> "DTS"
            C.ENCODING_DOLBY_TRUEHD -> "TrueHD"
            else -> "encoding $encoding"
        }

        fun audioChannels(f: Format): String? = when (f.channelCount) {
            1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; Format.NO_VALUE -> null; else -> "${f.channelCount}ch"
        }
    }
}

/**
 * Audio sync: the picture follows the audio clock, so reporting the clock [offsetUs] ahead shows
 * pictures sooner, which makes the sound come later. Unknown positions pass through.
 */
/** The HLS playlist named tracks the stream doesn't carry (report #166): Media3 can't bind them. */
internal fun hlsTracksMismatch(error: PlaybackException): Boolean =
    generateSequence<Throwable>(error) { it.cause }.any { it.message?.contains("Unable to bind a sample queue to TrackGroup") == true }

/** A decoder of the sound (not the picture) failed to start or to decode (GitHub #88). */
internal fun audioDecoderFailed(error: PlaybackException): Boolean =
    error is androidx.media3.exoplayer.ExoPlaybackException && error.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER &&
        error.rendererFormat?.sampleMimeType?.let(MimeTypes::isAudio) == true

/** The video's decoder couldn't be set up at all. */
internal fun videoDecoderFailed(error: PlaybackException): Boolean =
    error is androidx.media3.exoplayer.ExoPlaybackException && error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED &&
        error.rendererFormat?.sampleMimeType?.let(MimeTypes::isVideo) == true

/** The video's decoder started, and failed while decoding. */
internal fun videoDecoderBroke(error: PlaybackException): Boolean =
    error is androidx.media3.exoplayer.ExoPlaybackException && error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED &&
        error.rendererFormat?.sampleMimeType?.let(MimeTypes::isVideo) == true

internal fun shiftAudioClock(positionUs: Long, offsetUs: Long): Long =
    if (positionUs == AudioSink.CURRENT_POSITION_NOT_SET) positionUs else (positionUs + offsetUs).coerceAtLeast(0)

private fun isEnglish(language: String?) = language?.lowercase()?.let { it == "en" || it == "eng" || it.startsWith("en-") } == true

/** Of an archive's forms for a new start, the one in the place of the form playing now ([remaining] forms are still to try after it). */
internal fun sameArchiveForm(links: List<String>, remaining: Int): String? = links.getOrNull(links.size - 1 - remaining)

/** Xtream's archive links (/timeshift/…/Y-m-d:H-M/…, timeshift.php) start on whole minutes. */
private val MINUTE_ARCHIVE = Regex("""/timeshift/[^/?]+/[^/?]+/\d+/\d{4}-\d{2}-\d{2}:\d{2}-\d{2}/|/timeshift\.php\?""")

/** How long a jump in an archive that can't seek waits for the next one (a held arrow) before the archive reopens. */
private const val REOPEN_WAIT_MS = 700L

/** Discussion #184: how near "now" the programme on air plays from the archive (the server may not hold the last moments yet). */
private const val ARCHIVE_EDGE_MS = 60_000L

/** Discussion #184: how far into the programme on air from [spanStart] a jump may go: a little short of "now". */
internal fun onAirSeekLimit(spanStart: Long, nowMs: Long): Long = (nowMs - ARCHIVE_EDGE_MS - spanStart).coerceAtLeast(0)

/**
 * Discussion #184: a link of the programme on air (from [spanStart] to [spanEnd]) that began [linkStartMs] into it ended
 * [reachedMs] in. True: the archive goes on from there, still minutes behind "now". False: near now or at the programme's
 * end the channel plays live; so it does after a link that stopped within its first minute (trouble, not the end of what
 * the archive holds), rather than opening the same place again and again.
 */
internal fun archiveGoesOn(spanStart: Long, spanEnd: Long, linkStartMs: Long, reachedMs: Long, nowMs: Long): Boolean =
    reachedMs - linkStartMs >= ARCHIVE_EDGE_MS && spanStart + reachedMs < minOf(spanEnd, nowMs) - 2 * ARCHIVE_EDGE_MS

/**
 * Where a reopened archive starts (epoch ms), [targetMs] into the programme from [spanStart] to [spanEnd]: inside it, and on
 * a whole minute for links that name no seconds ([minutes]). A jump forward from [forwardFromMs] that a whole minute would
 * send back to or before that place goes on to the next minute.
 */
internal fun archiveReopenStart(spanStart: Long, spanEnd: Long, targetMs: Long, minutes: Boolean, forwardFromMs: Long?): Long {
    val last = maxOf(spanStart, spanEnd - 60_000)
    var start = (spanStart + targetMs.coerceAtLeast(0)).coerceIn(spanStart, last)
    if (minutes) {
        start = start / 60_000 * 60_000
        if (forwardFromMs != null && start <= spanStart + forwardFromMs) start += 60_000
    }
    return start.coerceIn(spanStart, last)
}

/** Subtitles on by default? Only for English sound, when the setting is on and "for all channels" is not deciding. */
/**
 * A server that ignores an archive's query (?utc=, playseek=) answers with its live window, so what plays is "now", not the
 * programme (GitHub #31, Markíza). Only the live link plus a query is judged: dedicated archive paths (timeshift_abs,
 * /timeshift/) can look live and are real archives. A growing list from the programme's start (EDEM) is long enough; a
 * sealed playseek answer comes as a "recording", then a fraction of the programme's length gives it away.
 */
internal fun archiveIgnored(
    formUrl: String, liveUrl: String?, isLive: Boolean, windowMs: Long, windowStartMs: Long, programmeStartMs: Long, programmeEndMs: Long, nowMs: Long,
): Boolean {
    if (liveUrl == null || formUrl == liveUrl || formUrl.substringBefore('?') != liveUrl.substringBefore('?')) return false
    val age = nowMs - programmeStartMs
    if (age < 10 * 60_000 || windowMs <= 0) return false
    // A list with a clock (EXT-X-PROGRAM-DATE-TIME, DASH): live TV when it starts nearer now than the programme. A
    // timeshift (Flussonic ?utc=) or a growing list (EDEM) starts at the programme, however short or live-style it is.
    if (isLive && windowStartMs != C.TIME_UNSET) return windowStartMs > programmeStartMs + age / 2
    if (isLive) return windowMs < age / 2
    // A recording much shorter than the programme: live TV only when Tiviate sealed the list (a playseek link,
    // SealCatchupInterceptor); any other short recording is a short archive and plays.
    val sealed = formUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true) && Regex("""[?&]playseek=""").containsMatchIn(formUrl)
    return sealed && windowMs < (programmeEndMs - programmeStartMs) / 4
}

/** For the log (D#99): what the archive link answered, "live-style list, 1 min, starts 4 min ago (the programme 277 min ago)". */
internal fun archiveListNote(isLive: Boolean, windowMs: Long, windowStartMs: Long, programmeStartMs: Long, nowMs: Long): String {
    fun min(ms: Long) = if (ms < 120_000) "${ms / 1000} s" else "${ms / 60_000} min"
    val kind = if (isLive) "live-style list" else "recording"
    val start = if (windowStartMs == C.TIME_UNSET) "no clock" else "starts ${min(nowMs - windowStartMs)} ago"
    return "$kind, ${min(windowMs)}, $start; the programme began ${min(nowMs - programmeStartMs)} ago"
}

/** A segment list's file names, without their queries (tokens change from one list to the next). */
internal fun segmentNames(urls: List<String>): Set<String> = urls.map { it.substringBefore('?').substringAfterLast('/') }.filter { it.isNotEmpty() }.toSet()

/** The segment names of the channel's live HLS list (its first variant when [url] is a master list); null when it isn't HLS. */
internal fun liveSegmentNames(http: OkHttpClient, url: String, headers: Map<String, String>): Set<String>? {
    val client = http.newBuilder().callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
    fun get(u: String): String = client.newCall(okhttp3.Request.Builder().url(u).apply { headers.forEach { (k, v) -> header(k, v) } }.build()).execute().use { it.body?.string().orEmpty() }
    fun lines(text: String) = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
    var text = get(url)
    if (!text.trimStart().startsWith("#EXTM3U")) return null
    if ("#EXT-X-STREAM-INF" in text) {
        val variant = lines(text).firstOrNull() ?: return null
        text = get(java.net.URI(url).resolve(variant).toString())
    }
    return segmentNames(lines(text))
}

/**
 * Report 319 (Pluto TV from a public list, stalling after a minute): such lists carry a fixed sid and deviceId that
 * everyone using the list shares, and Pluto builds each session's stream (with its adverts) by them. Each playback gets
 * its own sid, and this app run its own deviceId. Other hosts' links are left as they are.
 */
internal fun withOwnPlutoSession(url: String, sid: String, deviceId: String = PLUTO_DEVICE): String {
    val host = url.substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase()
    if (!(host == "pluto.tv" || host.endsWith(".pluto.tv")) || '?' !in url) return url
    return url.replace(Regex("([?&]sid=)[^&#]*"), "\$1$sid").replace(Regex("([?&]deviceId=)[^&#]*"), "\$1$deviceId")
}

private val PLUTO_DEVICE = java.util.UUID.randomUUID().toString()

/** The player's buffer limit for a heap of [heapMax] bytes: a quarter of it, between 16 MB and Media3's own ~144 MB. */
private const val AUDIO_PICK = 'a'
private const val TEXT_PICK = 't'

/** " ExoPlayerLib/1.11.1" in a User-Agent (GitHub #174). */
internal val EXO_AGENT = Regex("""\s*ExoPlayerLib/\S+""")

/** The stream's bytes weren't a format or list the player reads (as when a server sends a web page instead). */
internal fun unreadable(error: PlaybackException) = error.errorCode in setOf(
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
)

internal fun bufferLimitBytes(heapMax: Long): Int = (heapMax / 4).coerceIn(16L shl 20, 144L shl 20).toInt()

/** The HTTP status behind a playback error, if the server gave one. */
internal fun httpStatus(error: Throwable): Int? {
    var t: Throwable? = error
    while (t != null) {
        if (t is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) return t.responseCode
        // OkHttp turns a panel's 407 (its connection limit) into an error before there's a response: it read as "Can't
        // reach the stream" in 11 reports. As the code it is, it's "account in use elsewhere", with its longer retries.
        if (t is java.net.ProtocolException && t.message?.contains("HTTP_PROXY_AUTH (407)") == true) return 407
        t = t.cause
    }
    return null
}

/**
 * One log line on a channel's tracks: "*" on the ones playing, "(can't play)" on those this device can't decode. A report
 * then shows why a channel is silent or keeps one language (TOX3 reports, 5-6 Dec 2026).
 */
internal fun describeTracks(tracks: Tracks): String {
    fun of(type: Int): List<String> = tracks.groups.filter { it.type == type }.flatMap { g ->
        (0 until g.length).map { i ->
            val f = g.getTrackFormat(i)
            val mime = f.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT) ?: "?"
            val about = when (type) {
                C.TRACK_TYPE_VIDEO -> listOfNotNull(mime, "${f.width}×${f.height}".takeIf { f.width > 0 && f.height > 0 })
                C.TRACK_TYPE_AUDIO -> listOfNotNull(Media3Engine.audioCodec(f) ?: mime, Media3Engine.audioChannels(f), f.language)
                else -> listOf(f.language ?: mime)
            }
            // "Beyond specs": past what the decoder declares (level, size), yet it usually plays; Fire TV's HEVC said "can't play"
            // in every report while it played (reports 255–295).
            val support = when { g.isTrackSupported(i) -> null; g.isTrackSupported(i, true) -> "(beyond specs)"; else -> "(can't play)" }
            (about + listOfNotNull("*".takeIf { g.isTrackSelected(i) }, support)).joinToString(" ")
        }
    }
    val subtitles = of(C.TRACK_TYPE_TEXT)
    return listOfNotNull(
        "video " + of(C.TRACK_TYPE_VIDEO).joinToString(", ").ifEmpty { "none" },
        "audio " + of(C.TRACK_TYPE_AUDIO).joinToString(", ").ifEmpty { "none" },
        subtitles.takeIf { it.isNotEmpty() }?.let { "subtitles " + it.joinToString(", ") },
    ).joinToString("; ")
}

internal fun autoSubtitles(audioLanguage: String?, enabled: Boolean, forAll: Boolean): Boolean =
    enabled && !forAll && isEnglish(audioLanguage)

/** The playable tracks of one type. */
internal fun androidx.media3.common.Tracks.formats(type: Int): List<Format> =
    groups.filter { it.type == type }.flatMap { g -> (0 until g.length).filter(g::isTrackSupported).map(g::getTrackFormat) }

internal fun isClosedCaptions(f: Format): Boolean =
    listOf(f.sampleMimeType, f.codecs).any { it == MimeTypes.APPLICATION_CEA608 || it == MimeTypes.APPLICATION_CEA708 }

/**
 * Identity of a track format, used to re-find it after the track list changed. id (the TS PID for DVB)
 * and roleFlags tell apart two tracks of the same language (e.g. normal + hearing-impaired).
 */
internal fun trackKey(f: Format): String =
    listOf(f.sampleMimeType, f.codecs, f.language, f.label, f.id, f.roleFlags.toString()).joinToString("|") { it ?: "" }

/** Which subtitle track: English first, then one without a language; none otherwise. */
internal fun pickSubtitle(languages: List<String?>): Int? =
    languages.indexOfFirst(::isEnglish).takeIf { it >= 0 } ?: languages.indexOfFirst { it == null || it == "und" }.takeIf { it >= 0 }

/**
 * Media3 reads an HLS segment for only the codecs its playlist names: AAC sound in a playlist that names only the video is
 * left out (Raima's TOX3, reports #152 #153). For the second try on such a link, the segments are read for what they hold.
 * Used when the subtitle clock setting is off; with it on, [SubtitleClockHlsExtractorFactory] does the same and guards subtitles.
 */
private class HlsIgnoringPlaylistCodecs(
    private val base: androidx.media3.exoplayer.hls.HlsExtractorFactory,
) : androidx.media3.exoplayer.hls.HlsExtractorFactory by base {
    override fun createExtractor(
        uri: android.net.Uri, format: androidx.media3.common.Format, muxedCaptionFormats: List<androidx.media3.common.Format>?,
        timestampAdjuster: androidx.media3.common.util.TimestampAdjuster, responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: androidx.media3.extractor.ExtractorInput, playerId: androidx.media3.exoplayer.analytics.PlayerId,
    ) = base.createExtractor(
        uri, format.buildUpon().setCodecs(null).build(), muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId,
    )
}

/**
 * Media3's HLS reader as its no-argument default (CEA-608 offered, H.264/H.265 sample dependencies read), with I-frames
 * counted as keyframes: for streams without IDR frames (GitHub #221). Only that constructor sets the dependencies itself.
 */
private fun nonIdrHlsExtractors() = androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES, true)
    .experimentalSetCodecsToParseWithinGopSampleDependencies(C.VIDEO_CODEC_FLAG_H264 or C.VIDEO_CODEC_FLAG_H265)

/**
 * A live stream opened as it comes, its length unknown (report #234). With a length, Media3's TS reader jumps to the stream's
 * "end" to measure it: a second connection, which a live server answers with the stream from its start, and Media3 skips
 * through that until the watchdog starts over, every 20 s, with no error. VLC never asks for the end.
 */
@OptIn(UnstableApi::class)
private class LengthUnknown(private val upstream: androidx.media3.datasource.DataSource) : androidx.media3.datasource.DataSource by upstream {
    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        upstream.open(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }
}

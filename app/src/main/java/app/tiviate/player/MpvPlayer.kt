package app.tiviate.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import dev.jdtech.mpv.MPVLib

/**
 * The second player: libmpv with its own FFmpeg, for a live channel Media3 couldn't play (a picture or format problem). It
 * draws on the same video surface while Media3 stands aside; [Media3Engine] decides when (see its second-player notes).
 * The native libraries load on first use only, so a viewer who never needs it pays nothing for it at start.
 */
internal class MpvPlayer(private val context: Context) {

    interface Listener {
        /** The first picture is on screen (or the sound runs, for radio). */
        fun onPlaying()
        fun onBuffering(buffering: Boolean)
        fun onTracks()
        /** The stream stopped: an error, or the server ended it ([error] false). */
        fun onStopped(error: Boolean, detail: String)
    }

    /** One track as mpv lists it; [id] is what "aid"/"sid" take. */
    data class Track(val id: Int, val type: String, val language: String?, val title: String?, val codec: String?, val selected: Boolean, val channels: Int)

    var listener: Listener? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var mpv: MPVLib? = null

    /**
     * mpv's calls run on this thread, one after another. The screen's thread waits for each only so long ([onMpv]): it
     * waited for mpv's answer as the app left the screen while mpv's decoder had stalled, and the app froze.
     */
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "tiviate-mpv") }

    /** mpv missed an answer: it isn't asked again (each ask would hold the screen's thread [WAIT_MS] more). */
    @Volatile private var stuck = false

    /**
     * A start still under way on mpv's thread. The first one in a run sets up mpv's picture output and reads the device's
     * subtitle fonts, which took longer than [WAIT_MS] on TVs (reports 482, 488, 489): the screen froze for that long and
     * mpv was then given up on for the whole run. Nothing of a start is waited for now, and what is asked of mpv meanwhile
     * runs after it, in order.
     */
    @Volatile private var starting: java.util.concurrent.Future<*>? = null

    /**
     * A call that took longer than [WAIT_MS]. Reports 579, 614: a slow box asked for its tracks while mpv still opened its
     * decoder, and mpv was given up on for the whole run. It gets [BUSY_MS] now, and nothing waits for it meanwhile.
     */
    @Volatile private var busy: java.util.concurrent.Future<*>? = null

    /** [block] on mpv's thread, waited for at most [waitMs]; [orElse] without mpv, when it doesn't answer in time, or during a start. */
    private fun <T> onMpv(orElse: T, waitMs: Long = WAIT_MS, block: (MPVLib) -> T): T {
        val m = mpv ?: return orElse
        if (stuck) return orElse
        if (starting?.isDone == false || busy?.isDone == false) {
            worker.execute { runCatching { block(m) } }
            return orElse
        }
        val job = worker.submit<T> { block(m) }
        return try {
            job.get(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            busy = job
            worker.execute { main.post { if (active && !stuck) listener?.onTracks() } } // what wasn't known now
            main.postDelayed({
                if (!job.isDone && !stuck) {
                    giveUp()
                    if (active) listener?.onStopped(true, "mpv stopped answering")
                }
            }, BUSY_MS)
            orElse
        } catch (e: Exception) {
            orElse
        }
    }

    /** Given up on for this run, or not done yet, and maybe still holding the picture's surface: the usual player needs a new one. */
    val holdsTheScreen: Boolean get() = stuck || starting?.isDone == false || busy?.isDone == false

    /**
     * mpv gave no answer in time. Should it come back later, it stops and lets go of the picture then: what was asked of it
     * before (a channel to open) would otherwise still run, and play over the channel on screen. Then it is as after any other
     * stop, and can be used again: report 654's box was only slow, and lost its second player for the rest of the run.
     */
    private fun giveUp() {
        stuck = true
        surface = null
        app.tiviate.data.EventLog.problem("Player", "The second player stopped answering; the usual player takes the channels")
        val m = mpv ?: return
        worker.execute { runCatching { m.command(arrayOf("stop")); m.setPropertyString("vo", "null"); m.setOptionString("force-window", "no"); m.detachSurface() }.onSuccess { stuck = false } }
    }

    /** For tests: mpv's thread hangs for [ms], as on the TVs of reports 489 and 496. */
    @androidx.annotation.VisibleForTesting
    fun hang(ms: Long) = worker.execute { Thread.sleep(ms) }

    private var loadFailed = false
    private var surface: Surface? = null
    /** Events after a stop (mpv reports the stopped file) belong to no one. */
    @Volatile private var active = false
    private var started = false

    private val observer = object : MPVLib.EventObserver {
        override fun event(eventId: Int) { main.post { onEvent(eventId) } }
        override fun eventProperty(property: String, value: Boolean) { main.post { onFlag(property, value) } }
        override fun eventProperty(property: String) = Unit
        override fun eventProperty(property: String, value: Long) = Unit
        override fun eventProperty(property: String, value: Double) = Unit
        override fun eventProperty(property: String, value: String) = Unit
    }

    /** False where this build has no libmpv for the device (x86 boxes: left out of the GitHub APK to keep it small), or mpv stopped answering. */
    fun available(): Boolean = !stuck && lib() != null

    companion object {
        /** How long the screen's thread waits for one mpv call; a healthy one answers in milliseconds. */
        private const val WAIT_MS = 1_500L

        /** How long a slow call may take in all before mpv counts as stuck. */
        private const val BUSY_MS = 8_000L

        /** How long a start may take on mpv's own thread before mpv counts as stuck (nothing waits for it meanwhile). */
        private const val START_WAIT_MS = 20_000L

        /**
         * Whether this device can have the second player at all, without starting it: Android 8 or later, and this build's
         * libmpv for its processor (report 478: on Android 7 the option was there and did nothing).
         */
        fun supported(context: Context): Boolean =
            android.os.Build.VERSION.SDK_INT >= 26 && java.io.File(context.applicationInfo.nativeLibraryDir, "libmpv.so").exists()
    }

    private fun lib(): MPVLib? {
        mpv?.let { return it }
        // libmpv is built for Android 8 and later; on 7 (Formuler Z8 Pro and the like) Tiviate keeps the usual player only.
        if (loadFailed || android.os.Build.VERSION.SDK_INT < 26) return null
        return try {
            (MPVLib.create(context) ?: error("libmpv didn't start")).also { m ->
                // Pictures from the device's decoder, else FFmpeg's own decoders (mpv falls back by itself).
                m.setOptionString("vo", "gpu")
                m.setOptionString("gpu-context", "android")
                m.setOptionString("opengl-es", "yes")
                // The device's decoder with its pictures copied out, not drawn straight on the screen's surface: drawn
                // straight, it stalled when the surface went (the app leaving the screen) and mpv stopped answering.
                m.setOptionString("hwdec", "mediacodec-copy")
                m.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
                m.setOptionString("ao", "audiotrack,opensles")
                m.setOptionString("idle", "yes")
                m.setOptionString("force-window", "no")
                m.setOptionString("keep-open", "no")
                m.setOptionString("input-default-bindings", "no")
                // Live TV on a TV's memory: a small read-ahead and nothing kept behind.
                m.setOptionString("cache", "yes")
                m.setOptionString("demuxer-max-bytes", "32MiB")
                m.setOptionString("demuxer-max-back-bytes", "0")
                // Servers send TS in bursts with gaps of 8-9 s; a shorter wait read those as a dropped connection.
                m.setOptionString("network-timeout", "30")
                // The subtitle fonts: without a font configuration of its own, every start of the app read all of the
                // device's fonts again (1.5 s and more on TVs); with one, what it finds is kept in the app's cache.
                fontConfigDir()?.let { dir ->
                    m.setOptionString("config", "yes")
                    m.setOptionString("config-dir", dir)
                }
                m.init()
                m.addObserver(observer)
                m.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
                mpv = m
            }
        } catch (t: Throwable) {
            loadFailed = true
            app.tiviate.data.EventLog.note("Player", "The second player isn't available on this device: ${t.message ?: t.javaClass.simpleName}")
            null
        }
    }

    /**
     * The folder mpv reads its font configuration from: the device's fonts, and where to keep what it found in them.
     * Null when it can't be written (mpv then reads the fonts at each start, as before).
     */
    private fun fontConfigDir(): String? = runCatching {
        val dir = java.io.File(context.filesDir, "mpv").apply { mkdirs() }
        val cache = java.io.File(context.cacheDir, "mpv-fonts").apply { mkdirs() }
        val text = "<?xml version=\"1.0\"?>\n<!DOCTYPE fontconfig SYSTEM \"fonts.dtd\">\n<fontconfig>\n" +
            "  <dir>/system/fonts</dir>\n  <cachedir>${cache.absolutePath}</cachedir>\n</fontconfig>\n"
        java.io.File(dir, "fonts.conf").let { if (!it.exists() || it.readText() != text) it.writeText(text) }
        dir.absolutePath
    }.getOrNull()

    /**
     * Plays [url] on [surface]; false when mpv isn't available here. Not waited for ([starting]): [Listener.onPlaying]
     * says it plays, [Listener.onStopped] that it couldn't (or that mpv didn't start within [START_WAIT_MS]).
     */
    fun start(url: String, headers: Map<String, String>, userAgent: String, surface: Surface): Boolean {
        lib() ?: return false
        if (stuck) return false
        active = true
        started = false
        val began = android.os.SystemClock.elapsedRealtime()
        // Done once everything queued before it has run on mpv's thread; until then nothing waits for mpv ([onMpv]).
        val gate = java.util.concurrent.FutureTask<Unit> {
            val took = android.os.SystemClock.elapsedRealtime() - began
            if (took > WAIT_MS) app.tiviate.data.EventLog.note("Player", "The second player took ${took / 100 / 10f} s to start")
        }
        starting = gate
        attach(surface)
        onMpv(Unit) { m ->
            m.setPropertyString("user-agent", userAgent)
            // One header at a time: a value with a comma would split a comma list.
            m.command(arrayOf("change-list", "http-header-fields", "clr", ""))
            headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
                .forEach { (k, v) -> m.command(arrayOf("change-list", "http-header-fields", "append", "$k: $v")) }
            m.setPropertyBoolean("pause", false)
            m.setPropertyString("vid", "auto") // a channel after a hidden picture: its video again
            m.command(arrayOf("loadfile", url))
        }
        worker.execute(gate)
        main.postDelayed({
            if (starting === gate && !gate.isDone && !stuck) {
                giveUp()
                if (active) listener?.onStopped(true, "mpv didn't start")
            }
        }, START_WAIT_MS)
        return true
    }

    fun attach(target: Surface) {
        if (mpv == null || surface === target) return
        // From one surface to another: the video track rests meanwhile, as taking the picture output away mid-stream stalls mpv.
        val moving = surface != null
        if (moving) { onMpv(Unit) { m -> m.setPropertyString("vid", "no") }; detach() }
        surface = target
        onMpv(Unit) { m ->
            m.attachSurface(target)
            m.setOptionString("force-window", "yes")
            m.setPropertyString("vo", "gpu")
            if (moving) m.setPropertyString("vid", "auto")
        }
    }

    fun detach() {
        if (mpv == null || surface == null) return
        surface = null
        onMpv(Unit) { m ->
            m.setPropertyString("vo", "null")
            m.setOptionString("force-window", "no")
            m.detachSurface()
        }
    }

    /**
     * The picture's surface is going (the app hidden, a screen rebuilt): the video track is turned off first, so mpv's
     * decoder stops cleanly instead of stalling without a surface; the sound goes on ("Keep playing in the background").
     */
    fun suspendVideo() {
        if (mpv == null || surface == null) return
        onMpv(Unit) { m -> m.setPropertyString("vid", "no") }
        detach()
    }

    /** The surface is back: the picture on it again, with its video track. */
    fun resumeVideo(target: Surface) {
        attach(target)
        onMpv(Unit) { m -> m.setPropertyString("vid", "auto") }
    }

    fun stop() {
        active = false
        onMpv(Unit) { m -> m.command(arrayOf("stop")) }
        detach()
    }

    fun setPaused(paused: Boolean) { onMpv(Unit) { m -> m.setPropertyBoolean("pause", paused) } }

    fun release() {
        active = false
        val m = mpv ?: return
        mpv = null
        // Not waited for: the app is closing the player.
        worker.execute { runCatching { m.removeObserver(observer); m.destroy() } }
        worker.shutdown()
    }

    fun tracks(): List<Track> {
        return onMpv(emptyList()) { m -> readTracks(m) }
    }

    private fun readTracks(m: MPVLib): List<Track> {
        val count = m.getPropertyInt("track-list/count") ?: return emptyList()
        return (0 until count).mapNotNull { i ->
            val p = "track-list/$i/"
            Track(
                id = m.getPropertyInt(p + "id") ?: return@mapNotNull null,
                type = m.getPropertyString(p + "type").orEmpty(),
                language = m.getPropertyString(p + "lang"),
                title = m.getPropertyString(p + "title"),
                codec = m.getPropertyString(p + "codec"),
                selected = m.getPropertyBoolean(p + "selected") == true,
                channels = m.getPropertyInt(p + "demux-channel-count") ?: 0,
            )
        }
    }

    fun selectAudio(id: Int) { onMpv(Unit) { m -> m.setPropertyInt("aid", id) } }

    /** Null turns subtitles off. */
    fun selectSubtitle(id: Int?) { onMpv(Unit) { m -> if (id == null) m.setPropertyString("sid", "no") else m.setPropertyInt("sid", id) } }

    /** The decoder in use, for Stats: the device's ("mediacodec") or FFmpeg's software one. */
    fun decoder(): String? = onMpv(null) { m -> decoderOf(m) }

    private fun decoderOf(m: MPVLib): String? = m.getPropertyString("hwdec-current")?.let { if (it.isBlank() || it == "no") "FFmpeg (software)" else it }

    fun stats(): PlaybackStats = onMpv(PlaybackStats(engine = "mpv")) { m -> statsOf(m) }

    private fun statsOf(m: MPVLib): PlaybackStats {
        return PlaybackStats(
            videoCodec = m.getPropertyString("video-codec"),
            width = m.getPropertyInt("video-params/w") ?: 0,
            height = m.getPropertyInt("video-params/h") ?: 0,
            frameRate = (m.getPropertyDouble("estimated-vf-fps") ?: m.getPropertyDouble("container-fps"))?.toFloat(),
            videoBitrate = m.getPropertyInt("video-bitrate"),
            audioCodec = m.getPropertyString("audio-codec-name"),
            audioChannels = m.getPropertyInt("audio-params/channel-count") ?: 0,
            sampleRate = m.getPropertyInt("audio-params/samplerate") ?: 0,
            bufferedMs = ((m.getPropertyDouble("demuxer-cache-duration") ?: 0.0) * 1000).toLong(),
            droppedFrames = (m.getPropertyInt("frame-drop-count") ?: 0) + (m.getPropertyInt("decoder-frame-drop-count") ?: 0),
            engine = "mpv",
            decoder = decoderOf(m),
            hdr = m.getPropertyString("video-params/gamma")?.let { g -> when (g) { "pq" -> "PQ (HDR, shown as SDR)"; "hlg" -> "HLG (shown as SDR)"; else -> null } },
        )
    }

    private fun onEvent(id: Int) {
        if (!active) return
        when (id) {
            MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> listener?.onTracks()
            MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> if (!started) { started = true; listener?.onPlaying() }
            // This libmpv gives no reason with the end of a file: one that never played couldn't be opened or decoded;
            // one that played was ended by the server.
            MPVLib.MpvEvent.MPV_EVENT_END_FILE -> listener?.onStopped(!started, if (started) "the stream ended" else "mpv couldn't open or decode it")
        }
    }

    private fun onFlag(property: String, value: Boolean) {
        if (active && property == "paused-for-cache") listener?.onBuffering(value)
    }
}

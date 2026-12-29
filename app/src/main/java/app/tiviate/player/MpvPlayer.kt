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
    private var mpv: MPVLib? = null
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

    /** False where this build has no libmpv for the device (x86 boxes: left out of the GitHub APK to keep it small). */
    fun available(): Boolean = lib() != null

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
                m.setOptionString("hwdec", "mediacodec,mediacodec-copy")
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

    /** Plays [url] on [surface]; false when mpv isn't available here. */
    fun start(url: String, headers: Map<String, String>, userAgent: String, surface: Surface): Boolean {
        val m = lib() ?: return false
        attach(surface)
        m.setPropertyString("user-agent", userAgent)
        // One header at a time: a value with a comma would split a comma list.
        m.command(arrayOf("change-list", "http-header-fields", "clr", ""))
        headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
            .forEach { (k, v) -> m.command(arrayOf("change-list", "http-header-fields", "append", "$k: $v")) }
        active = true
        started = false
        m.setPropertyBoolean("pause", false)
        m.command(arrayOf("loadfile", url))
        return true
    }

    fun attach(target: Surface) {
        val m = mpv ?: return
        if (surface === target) return
        if (surface != null) detach()
        surface = target
        m.attachSurface(target)
        m.setOptionString("force-window", "yes")
        m.setPropertyString("vo", "gpu")
    }

    fun detach() {
        val m = mpv ?: return
        if (surface == null) return
        m.setPropertyString("vo", "null")
        m.setOptionString("force-window", "no")
        m.detachSurface()
        surface = null
    }

    fun stop() {
        active = false
        val m = mpv ?: return
        m.command(arrayOf("stop"))
        detach()
    }

    fun setPaused(paused: Boolean) { mpv?.setPropertyBoolean("pause", paused) }

    fun release() {
        active = false
        val m = mpv ?: return
        mpv = null
        runCatching { m.removeObserver(observer); m.destroy() }
    }

    fun tracks(): List<Track> {
        val m = mpv ?: return emptyList()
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

    fun selectAudio(id: Int) { mpv?.setPropertyInt("aid", id) }

    /** Null turns subtitles off. */
    fun selectSubtitle(id: Int?) { if (id == null) mpv?.setPropertyString("sid", "no") else mpv?.setPropertyInt("sid", id) }

    /** The decoder in use, for Stats: the device's ("mediacodec") or FFmpeg's software one. */
    fun decoder(): String? = mpv?.getPropertyString("hwdec-current")?.let { if (it.isBlank() || it == "no") "FFmpeg (software)" else it }

    fun stats(): PlaybackStats {
        val m = mpv ?: return PlaybackStats()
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
            decoder = decoder(),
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

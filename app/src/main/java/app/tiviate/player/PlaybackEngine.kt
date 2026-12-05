package app.tiviate.player

import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.StateFlow

/** A subtitle file (.srt or .vtt) to show with a film; [label] names it in the subtitles list. */
data class ExternalSubtitle(val path: String, val language: String?, val label: String)

data class TrackOption(val groupIndex: Int, val trackIndex: Int, val label: String, val selected: Boolean, val language: String? = null)

/** What the Stats overlay shows; null/0 where the stream doesn't say. */
data class PlaybackStats(
    val videoCodec: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float? = null,
    val videoBitrate: Int? = null,
    val audioCodec: String? = null,
    val audioChannels: Int = 0,
    val sampleRate: Int = 0,
    val bufferedMs: Long = 0,
    val droppedFrames: Int = 0,
    val bandwidthKbps: Long = 0,
)

data class PlaybackState(
    val channelKey: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isPaused: Boolean = false,
    /** Set when playback has given up; [error] is its title for simple checks. */
    val issue: PlaybackIssue? = null,
    val issueDetail: String? = null,
    val error: String? = null,
    /** The new channel's first picture is on screen: the frame kept from the previous one can go. */
    val firstFrame: Boolean = false,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val frameRate: Float? = null,
    val audioLabel: String? = null,
    val retrying: Int = 0,
    /** Short status shown under the spinner while recovering (e.g. provider busy). */
    val notice: String? = null,
)

/** Where playback is in a stream that can be moved through (films, or live with a rewind window). */
data class SeekInfo(val positionMs: Long, val durationMs: Long, val live: Boolean)

/**
 * The small surface the UI needs from a player. Media3 is the implementation today; another
 * engine (e.g. libVLC) can be added later without touching screens.
 */
interface PlaybackEngine {
    val state: StateFlow<PlaybackState>
    /** [startAtMs]: where a film starts (resume); 0 = the start, or the live edge. */
    fun play(
        url: String, headers: Map<String, String>, userAgent: String, channelKey: String, startAtMs: Long = 0,
        /** A protected channel's DRM; [manifestMime]: the stream type its playlist states. */
        drm: DrmSpec? = null, manifestMime: String? = null,
        /** Other links for the same thing, tried in turn while none has opened (archive links vary by server). */
        alternatives: List<String> = emptyList(),
        /** A subtitle file shown with a film (downloaded from the internet). */
        subtitle: ExternalSubtitle? = null,
        /** A stand-in link from another playlist: no reconnects until it has played once. */
        quick: Boolean = false,
    )
    /** The UI has pointed the player at the switch's new surface: the new stream may start there. */
    fun surfaceReady() {}
    fun togglePause()
    fun retryNow()
    fun stop()
    fun release()
    fun audioTracks(): List<TrackOption>
    fun textTracks(): List<TrackOption>
    fun videoTracks(): List<TrackOption>
    /** Null = automatic quality. */
    fun selectVideo(option: TrackOption?)
    fun stats(): PlaybackStats
    fun selectAudio(option: TrackOption)
    /** Null turns subtitles off. */
    fun selectText(option: TrackOption?)
    fun bindView(view: PlayerView)
    /**
     * Point the player at [view] for a switch. Unlike [bindView], this detaches the previously
     * bound view first, so Media3 really re-points the video output even when the view still holds
     * the same player (PlayerView.setPlayer returns early in that case). The detached view keeps its
     * last frame via setKeepContentOnPlayerReset(true). Safe to call again for the same view.
     */
    fun switchView(view: PlayerView) {}
    /** Null for ordinary live channels, which can't be moved through. */
    fun seekInfo(): SeekInfo?
    fun seekTo(positionMs: Long)
    fun seekBy(deltaMs: Long)
    /** Films' Speed button (Settings → Playback); every new stream starts at normal speed. */
    fun setSpeed(speed: Float)
    val speed: Float
}

package app.tiviate.ui.player

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * "Media buttons change channel" (GitHub #76: a car's steering wheel through ScreenOnAuto). Without a media session,
 * Android sent Next/Previous to the last music app (Spotify started, Tiviate froze). With one, headphone, Bluetooth and
 * car buttons come here: Next and Previous change channel, Play/Pause pauses. Android's own session, no extra library.
 *
 * The session carries the channel's name as its title: Android Auto only passes a car's Next/Previous to a phone app
 * that is not an Android Auto app when its session has a title, and skipped Tiviate's untitled one (Spotify again).
 */
@Composable
fun MediaButtonsSession(channelName: String?, onNext: () -> Unit, onPrevious: () -> Unit, onPlayPause: () -> Unit) {
    val context = LocalContext.current
    val next by rememberUpdatedState(onNext)
    val previous by rememberUpdatedState(onPrevious)
    val playPause by rememberUpdatedState(onPlayPause)
    val session = remember(context) { MediaSession(context, app.tiviate.APP_NAME) }
    DisposableEffect(session) {
        session.setCallback(object : MediaSession.Callback() {
            override fun onSkipToNext() = next()
            override fun onSkipToPrevious() = previous()
            // Always "playing" for Android, so the one Play/Pause button arrives as onPause: both simply toggle.
            override fun onPlay() = playPause()
            override fun onPause() = playPause()
        })
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE,
                )
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build(),
        )
        session.isActive = true
        onDispose {
            session.isActive = false
            session.release()
        }
    }
    LaunchedEffect(session, channelName) {
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, mediaTitle(channelName)).build())
    }
}

/** The session's title: the channel's name, or the app's while nothing has a name (Android Auto needs one either way). */
internal fun mediaTitle(channelName: String?): String = channelName?.takeIf { it.isNotBlank() } ?: app.tiviate.APP_NAME

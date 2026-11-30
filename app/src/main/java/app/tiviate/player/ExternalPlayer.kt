package app.tiviate.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Hands a stream to another installed player (VLC, MX Player…) when the built-in engine can't play it. */
object ExternalPlayer {
    /** A stream was just handed to another player: Tiviate's own sound must not go on in the background (cleared on return). */
    @Volatile var handedOff = false

    fun open(context: Context, url: String, title: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(url), "video/*")
            .putExtra("title", title)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            handedOff = true
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }
}

package app.tiviate

import android.content.ContentProvider
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.TextPaint
import android.text.TextUtils
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.runBlocking

/**
 * Discussion #133: the cards of Tiviate's rows on the TV's home screen (Favorites, Recent), wide (16:9) with the channel's
 * logo fitted inside, so wide logos aren't cut off by square cards; the channel's name when it has no logo. The launcher
 * reads them from here (`content://<app>.cards/<playlist id>/<channel key>`), as Jellyfin's Android TV app serves its row
 * pictures. Only a channel of a playlist can be asked for: the address names no web link of its own.
 */
class HomeCards : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = MIME
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException("Read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException("Read-only")

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only")
        val segments = uri.pathSegments
        val playlistId = segments.getOrNull(0)?.toLongOrNull() ?: throw FileNotFoundException("No channel")
        val key = segments.getOrNull(1) ?: throw FileNotFoundException("No channel")
        val context = context ?: throw FileNotFoundException("Not ready")
        val graph = (context.applicationContext as TiviateApp).graph
        return openPipeHelper(uri, MIME, null, null) { output, _, _, _, _ ->
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(output).use { stream ->
                    val channel = runBlocking { graph.db.channels().byKey(playlistId, key) }
                    val logoUrl = channel?.let { it.logoUrl ?: it.logoFallback }?.takeIf { it.startsWith("http") }
                    val logo = logoUrl?.let { link ->
                        runCatching {
                            runBlocking { SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(link).allowHardware(false).build()) }.image?.toBitmap()
                        }.getOrNull()
                    }
                    card(logo, channel?.name.orEmpty()).compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            } catch (_: IOException) {
                // The launcher may close the pipe before the picture is written.
            } catch (e: Exception) {
                android.util.Log.w("Tiviate", "Home card", e)
            }
        }
    }

    companion object {
        private const val MIME = "image/png"
        private const val WIDTH = 640
        private const val HEIGHT = 360
        private const val CARD_BACKGROUND = 0x80808080.toInt()

        /** The card's address for [playlistId]'s channel [stableKey]. */
        fun uri(packageName: String, playlistId: Long, stableKey: String): Uri =
            Uri.Builder().scheme("content").authority("$packageName.cards").appendPath(playlistId.toString()).appendPath(stableKey).build()

        /** [logo] fitted inside a dark 16:9 card with room around it, or [name] when there is no logo. */
        internal fun card(logo: Bitmap?, name: String): Bitmap {
            val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            // Discussion #195 (dav-hofmann): dark logos vanished on the dark navy; a half-clear mid grey keeps dark and
            // light logos readable over the launcher's own background.
            canvas.drawColor(CARD_BACKGROUND)
            if (logo != null && logo.width > 0 && logo.height > 0) {
                val scale = minOf(WIDTH * 0.72f / logo.width, HEIGHT * 0.62f / logo.height)
                val w = logo.width * scale
                val h = logo.height * scale
                canvas.drawBitmap(logo, null, RectF((WIDTH - w) / 2, (HEIGHT - h) / 2, (WIDTH + w) / 2, (HEIGHT + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
            } else {
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE8EEF7.toInt(); textSize = 52f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
                val text = TextUtils.ellipsize(name, paint, WIDTH * 0.86f, TextUtils.TruncateAt.END).toString()
                canvas.drawText(text, WIDTH / 2f, HEIGHT / 2f - (paint.descent() + paint.ascent()) / 2, paint)
            }
            return out
        }
    }
}

package app.tiviate.player

import app.tiviate.core.catchup.CatchupSeal
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * The player's own connection filter: when a catch-up playlist arrives looking like live TV (no
 * `#EXT-X-ENDLIST`), the end tag the recording already deserves is added on the way through. This
 * runs only for the player's requests for a catch-up link (`…playseek=…`), never for the playlists,
 * guide or logos the rest of the app loads — those keep the plain client.
 */
internal class SealCatchupInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (!url.encodedPath.endsWith(".m3u8", ignoreCase = true) || url.queryParameter("playseek") == null) return chain.proceed(request)
        val response = chain.proceed(request)
        if (!response.isSuccessful) return response
        val type = response.body?.contentType()
        val text = try {
            response.body?.string()
        } catch (e: IOException) {
            return response
        } ?: return response
        // The body is read as text here, so the length (and any encoding) the provider sent no longer applies.
        val headers = response.headers.newBuilder().removeAll("Content-Length").removeAll("Content-Encoding").build()
        return response.newBuilder().headers(headers).body(CatchupSeal.seal(text).toResponseBody(type)).build()
    }
}

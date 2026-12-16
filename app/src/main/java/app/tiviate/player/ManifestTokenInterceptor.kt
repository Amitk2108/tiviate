package app.tiviate.player

import java.util.concurrent.ConcurrentHashMap
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Carries a DASH manifest's address token to the requests that follow it on the same server. Jio channels in playlists
 * that link through a proxy (an email, 16 Dec: "Error 403 Your provider denied access" on Star Plus, fine in TiviMate)
 * get their manifest only as `index.mpd?__hdnea__=…`, and it names its segments relative to itself: Media3 resolves them
 * without the query, so the CDN refuses every segment. Only requests with no query of their own get the token, and each
 * stream start has its own instance, so a token never reaches another channel.
 */
internal class ManifestTokenInterceptor : Interceptor {
    private val tokens = ConcurrentHashMap<String, String>()

    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        val url = request.url
        if (url.encodedQuery == null) tokens[url.host]?.let { query -> request = request.newBuilder().url(url.newBuilder().encodedQuery(query).build()).build() }
        val response = chain.proceed(request)
        val final = response.request.url // after redirects
        val query = final.encodedQuery
        if (response.isSuccessful && query != null && final.encodedPath.endsWith(".mpd", ignoreCase = true)) tokens[final.host] = query
        return response
    }
}

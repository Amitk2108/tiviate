package app.tiviate.data.sync

import android.os.Build
import app.tiviate.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.net.Inet4Address
import java.net.InetAddress
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

object HttpClients {

    val defaultUserAgent: String =
        "Tiviate/${BuildConfig.VERSION_NAME} (Linux; Android ${Build.VERSION.RELEASE}) ExoPlayerLib/1.11.1"

    /**
     * One shared client (one connection pool) for playlists, guides, logos and streams.
     * Follows http↔https redirects, which IPTV providers and CDNs use heavily.
     */
    fun create(userAgent: String = defaultUserAgent): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .dns(Ipv4FirstDns())
        .addInterceptor(SealCatchupInterceptor())
        .addInterceptor { chain ->
            val req = chain.request()
            chain.proceed(if (req.header("User-Agent") == null) req.newBuilder().header("User-Agent", userAgent).build() else req)
        }
        .build()
}

/**
 * Providers hand catch-up over as a live list (no `#EXT-X-ENDLIST`) until the window is a couple of hours
 * old. The player then treats the archive as live — the bar cannot be moved past the few minutes it calls
 * its window, and the programme never "ends" — so the list is sealed the moment it arrives, which makes it
 * the recording it already is.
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
        val sealed = if (text.contains("#EXTM3U") && !text.contains("#EXT-X-ENDLIST")) text.trimEnd() + "\n#EXT-X-ENDLIST\n" else text
        return response.newBuilder().headers(headers).body(sealed.toResponseBody(type)).build()
    }
}

/**
 * Lists IPv4 addresses before IPv6 ones. Networks with half-working IPv6 (and the Android emulator)
 * accept IPv6 connections that never deliver data, which stalls logos and streams; IPv6 stays as the
 * fallback when a host has no IPv4 address or IPv4 fails.
 */
class Ipv4FirstDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val (v4, other) = delegate.lookup(hostname).partition { it is Inet4Address }
        return v4 + other
    }
}

/** A sync failure with a message suitable to show the user. */
class SyncException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Executes a GET and returns the open response; throws [SyncException] for non-2xx statuses. */
internal fun OkHttpClient.getOrThrow(url: String, userAgent: String?, what: String): Response {
    val request = Request.Builder().url(url).apply { if (!userAgent.isNullOrBlank()) header("User-Agent", userAgent) }.build()
    val response = try {
        newCall(request).execute()
    } catch (e: IOException) {
        throw SyncException("$what download failed: ${e.message ?: e.javaClass.simpleName}", e)
    }
    if (!response.isSuccessful) {
        response.close()
        throw SyncException("$what download failed: HTTP ${response.code}")
    }
    return response
}

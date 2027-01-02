package app.tiviate.data.sync

import android.os.Build
import app.tiviate.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.net.Inet4Address
import java.net.InetAddress
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

object HttpClients {

    val defaultUserAgent: String =
        "${app.tiviate.APP_NAME}/${BuildConfig.VERSION_NAME} (Linux; Android ${Build.VERSION.RELEASE}) ExoPlayerLib/1.11.1"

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
        .cookieJar(SessionCookies())
        // Report 886: a broken host ("i.postiã&") passes as a link, then OkHttp throws an IllegalArgumentException that closes the app.
        .addInterceptor { chain ->
            try { chain.proceed(chain.request()) } catch (e: IllegalArgumentException) { throw IOException("Bad address: ${e.message}", e) }
        }
        .addInterceptor { chain ->
            val original = chain.request()
            val req = withUrlLogin(original).let { if (it.header("User-Agent") == null) it.newBuilder().header("User-Agent", userAgent).build() else it }
            val response = chain.proceed(req)
            // Discussion #208 (SileC): Tvheadend asks for Digest by default, not Basic: answered once with the address's login.
            val challenge = response.headers("WWW-Authenticate").firstOrNull { it.startsWith("Digest", ignoreCase = true) }
            val url = original.url
            if (response.code != 401 || challenge == null || url.username.isEmpty() || original.header("Authorization") != null) return@addInterceptor response
            response.close()
            val path = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
            chain.proceed(req.newBuilder().header("Authorization", digestLogin(challenge, req.method, path, url.username, url.password)).build())
        }
        .build()

    /** The answer to a Digest challenge (RFC 7616: MD5 or SHA-256, qop "auth" or none). */
    internal fun digestLogin(
        challenge: String, method: String, uri: String, user: String, password: String,
        cnonce: String = java.util.UUID.randomUUID().toString().replace("-", "").take(16), nc: String = "00000001",
    ): String {
        val p = Regex("""(\w+)=(?:"([^"]*)"|([^,\s]*))""").findAll(challenge.substringAfter(' '))
            .associate { it.groupValues[1].lowercase() to it.groupValues[2].ifEmpty { it.groupValues[3] } }
        val realm = p["realm"].orEmpty()
        val nonce = p["nonce"].orEmpty()
        val qop = p["qop"]?.split(',')?.map { it.trim() }?.firstOrNull { it == "auth" }
        val algorithm = p["algorithm"]
        val digest = java.security.MessageDigest.getInstance(if (algorithm?.startsWith("SHA-256", ignoreCase = true) == true) "SHA-256" else "MD5")
        fun h(s: String) = digest.digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        val ha1 = h("$user:$realm:$password")
        val ha2 = h("$method:$uri")
        val response = if (qop != null) h("$ha1:$nonce:$nc:$cnonce:$qop:$ha2") else h("$ha1:$nonce:$ha2")
        return buildString {
            append("Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$response\"")
            if (qop != null) append(", qop=$qop, nc=$nc, cnonce=\"$cnonce\"")
            p["opaque"]?.let { append(", opaque=\"$it\"") }
            algorithm?.let { append(", algorithm=$it") }
        }
    }

    /**
     * GitHub #193 (zlxyc, a Tvheadend link "http://user:pass@host:9981/playlist/auth/channels"): the login in the address
     * was never sent, as OkHttp doesn't, and the server answered 401. It goes as HTTP Basic login, as browsers send it, and
     * leaves the address. A request that already carries its own login keeps it.
     */
    internal fun withUrlLogin(req: Request): Request {
        val url = req.url
        if (url.username.isEmpty() || req.header("Authorization") != null) return req
        return req.newBuilder()
            .url(url.newBuilder().username("").password("").build())
            .header("Authorization", okhttp3.Credentials.basic(url.username, url.password))
            .build()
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

/**
 * The cookies servers set, sent back to them until Tiviate closes, as browsers and other players do: some providers set
 * a session cookie on one request (a playlist, an "activate" channel) and refuse the streams without it. Memory only.
 */
class SessionCookies : okhttp3.CookieJar {
    // Many connections at once: a CopyOnWriteArrayList's removeAll {} from two of them closed Tiviate (report #249).
    private val jar = ArrayList<okhttp3.Cookie>()

    @Synchronized
    override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) {
        for (c in cookies) {
            jar.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
            if (c.expiresAt > System.currentTimeMillis()) jar += c
        }
    }

    @Synchronized
    override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> {
        val now = System.currentTimeMillis()
        jar.removeAll { it.expiresAt <= now }
        return jar.filter { it.matches(url) }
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

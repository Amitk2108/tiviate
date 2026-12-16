package app.tiviate.player

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Jio links through a playlist proxy: the manifest's token must reach its relative segments (403 otherwise). */
class ManifestTokenInterceptorTest {
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val token = url.queryParameter("__hdnea__") == "tok"
                return when {
                    url.encodedPath == "/proxy.mpd" -> MockResponse().setResponseCode(302).setHeader("Location", "/cdn/index.mpd?__hdnea__=tok")
                    url.encodedPath.startsWith("/cdn/") -> if (token) MockResponse().setBody("ok") else MockResponse().setResponseCode(403)
                    else -> MockResponse().setBody("other")
                }
            }
        }
        start()
    }
    private val client = OkHttpClient.Builder().addInterceptor(ManifestTokenInterceptor()).build()

    @After
    fun tearDown() = server.shutdown()

    private fun get(path: String) = client.newCall(Request.Builder().url(server.url(path)).build()).execute().use { it.code }

    @Test
    fun theManifestsTokenReachesItsSegments() {
        assertEquals(200, get("/proxy.mpd?id=1132"))
        assertEquals(200, get("/cdn/dash/seg-1.dash"))
        assertEquals(403, get("/cdn/dash/seg-2.dash?own=1")) // a request with its own query keeps it
    }

    @Test
    fun withoutAManifestNothingIsAdded() {
        assertEquals(403, get("/cdn/dash/seg-1.dash"))
    }
}

package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Discussion #208 (SileC): Tvheadend asks for a Digest login; the one in the link answers it. */
@RunWith(AndroidJUnit4::class)
class UrlDigestLoginTest {
    /** RFC 2617's own example (section 3.5). */
    @Test
    fun theAnswerIsTheRfcsOne() {
        val answer = HttpClients.digestLogin(
            "Digest realm=\"testrealm@host.com\", qop=\"auth,auth-int\", nonce=\"dcd98b7102dd2f0e8b11d0f600bfb0c093\", opaque=\"5ccc069c403ebaf9f0171e9517f40e41\"",
            "GET", "/dir/index.html", "Mufasa", "Circle Of Life", cnonce = "0a4f113b", nc = "00000001",
        )
        assertTrue(answer, answer.contains("response=\"6629fae49393a05397450978507c4ef1\""))
        assertTrue(answer.contains("qop=auth, nc=00000001, cnonce=\"0a4f113b\"") && answer.contains("opaque=\"5ccc069c403ebaf9f0171e9517f40e41\""))
    }

    @Test
    fun aTvheadendLinkWithItsLoginLoadsAfterTheDigestChallenge() {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization").orEmpty()
                if (!auth.startsWith("Digest ")) return MockResponse().setResponseCode(401).addHeader("WWW-Authenticate", "Digest realm=\"tvheadend\", qop=\"auth\", nonce=\"abc123\"")
                val cnonce = Regex("cnonce=\"([^\"]+)\"").find(auth)!!.groupValues[1]
                val expected = HttpClients.digestLogin("Digest realm=\"tvheadend\", qop=\"auth\", nonce=\"abc123\"", "GET", "/playlist/auth/channels?profile=pass", "tv", "p@ss", cnonce = cnonce)
                return if (auth == expected) MockResponse().setBody("#EXTM3U\n") else MockResponse().setResponseCode(403)
            }
        }
        server.start()
        try {
            val url = server.url("/playlist/auth/channels?profile=pass").newBuilder().username("tv").password("p@ss").build()
            val answer = HttpClients.create().newCall(Request.Builder().url(url).build()).execute()
            assertEquals(200, answer.code)
            assertEquals("#EXTM3U\n", answer.body!!.string())
        } finally {
            server.shutdown()
        }
    }
}

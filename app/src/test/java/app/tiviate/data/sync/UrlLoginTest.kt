package app.tiviate.data.sync

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** GitHub #193: a login written in the link ("http://user:pass@host/…") is sent as HTTP Basic login. */
class UrlLoginTest {
    @Test
    fun theLoginInTheLinkIsSentAsBasic() {
        val req = HttpClients.withUrlLogin(Request.Builder().url("http://tv:p%40ss@192.168.1.5:9981/playlist/auth/channels").build())
        assertEquals("Basic " + java.util.Base64.getEncoder().encodeToString("tv:p@ss".toByteArray()), req.header("Authorization"))
        assertEquals("http://192.168.1.5:9981/playlist/auth/channels", req.url.toString())
    }

    @Test
    fun linksWithoutALoginAndOwnLoginsAreLeftAlone() {
        val plain = Request.Builder().url("http://host/list.m3u").build()
        assertSame(plain, HttpClients.withUrlLogin(plain))
        assertNull(HttpClients.withUrlLogin(plain).header("Authorization"))
        val own = Request.Builder().url("http://a:b@host/x").header("Authorization", "Bearer t").build()
        assertEquals("Bearer t", HttpClients.withUrlLogin(own).header("Authorization"))
    }
}

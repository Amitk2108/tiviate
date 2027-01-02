package app.tiviate.data.sync

import java.io.IOException
import okhttp3.Request
import org.junit.Assert.assertThrows
import org.junit.Test

/** Report 886: a logo's broken address ("i.postiã&…") passed as a link, and OkHttp threw on its own thread: the app closed. */
class BadHostTest {
    @Test
    fun aBrokenAddressIsAFailedRequest() {
        val request = Request.Builder().url("http://i.postiã&/logo.png").build()
        assertThrows(IOException::class.java) { HttpClients.create().newCall(request).execute().close() }
    }
}

package app.tiviate.core.xtream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XtreamM3uLinkTest {

    @Test
    fun plainGetPhpLink() {
        assertEquals(XtreamCredentials("http://host", "u", "p"), xtreamCredentialsFromM3uUrl("http://host/get.php?username=u&password=p"))
        assertEquals(XtreamCredentials("http://host", "u", "p"), xtreamCredentialsFromM3uUrl(" HTTP://host/GET.PHP?username=u&password=p "))
    }

    @Test
    fun httpsWithPort() {
        assertEquals(XtreamCredentials("https://host:8443", "u", "p"), xtreamCredentialsFromM3uUrl("https://host:8443/get.php?username=u&password=p"))
    }

    @Test
    fun pathPrefixBeforeGetPhpStaysInTheServer() {
        assertEquals(XtreamCredentials("http://host:8080/sub", "u", "p"), xtreamCredentialsFromM3uUrl("http://host:8080/sub/get.php?username=u&password=p"))
    }

    /** Read the way the panel reads its own link: %40 is "@" and "+" a space; a stray "%" is taken as written. */
    @Test
    fun loginIsUrlDecoded() {
        assertEquals(
            XtreamCredentials("http://h", "me@mail.com", "p@ss word"),
            xtreamCredentialsFromM3uUrl("http://h/get.php?username=me%40mail.com&password=p%40ss+word"),
        )
        assertEquals("100%", xtreamCredentialsFromM3uUrl("http://h/get.php?username=u&password=100%")?.password)
    }

    @Test
    fun missingPasswordIsNoLogin() {
        assertNull(xtreamCredentialsFromM3uUrl("http://h/get.php?username=u&type=m3u"))
        assertNull(xtreamCredentialsFromM3uUrl("http://h/get.php?username=u&password="))
        assertNull(xtreamCredentialsFromM3uUrl("http://h/get.php"))
    }

    @Test
    fun otherLinksAreNotXtreamPanels() {
        assertNull(xtreamCredentialsFromM3uUrl("http://h/playlist.m3u?username=u&password=p"))
        assertNull(xtreamCredentialsFromM3uUrl("http://h/xget.php?username=u&password=p"))
        assertNull(xtreamCredentialsFromM3uUrl("http://h/player_api.php?username=u&password=p"))
        assertNull(xtreamCredentialsFromM3uUrl("ftp://h/get.php?username=u&password=p"))
        assertNull(xtreamCredentialsFromM3uUrl("content://files/get.php?username=u&password=p"))
    }

    @Test
    fun extraParametersAreIgnored() {
        assertEquals(
            XtreamCredentials("http://h:80", "u", "p"),
            xtreamCredentialsFromM3uUrl("http://h:80/get.php?username=u&password=p&type=m3u_plus&output=ts"),
        )
        assertEquals(
            XtreamCredentials("http://h", "u", "p"),
            xtreamCredentialsFromM3uUrl("http://h/get.php?type=m3u_plus&password=p&output=ts&username=u#top"),
        )
    }
}

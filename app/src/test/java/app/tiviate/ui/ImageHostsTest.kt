package app.tiviate.ui

import app.tiviate.ui.components.ImageHosts
import app.tiviate.ui.components.imageCandidates
import org.junit.Assert.assertEquals
import org.junit.Test

/** Posters from an http-only provider waited for a dead https attempt each time; the host's answer is learnt. */
class ImageHostsTest {

    private val hosts = ImageHosts()

    @Test
    fun anUnknownHostIsTriedOverHttpsFirst() {
        assertEquals(listOf("https://a.tv/1.jpg", "http://a.tv/1.jpg"), hosts.order(imageCandidates("http://a.tv/1.jpg")))
    }

    @Test
    fun onceHttpWorkedWhereHttpsFailedTheHostsImagesTryHttpFirst() {
        hosts.failed("https://a.tv:8080/1.jpg")
        hosts.worked("http://a.tv:8080/1.jpg")
        assertEquals(listOf("http://a.tv:8080/2.jpg", "https://a.tv:8080/2.jpg"), hosts.order(imageCandidates("http://a.tv:8080/2.jpg")))
        assertEquals("another port is another server", listOf("https://a.tv/1.jpg", "http://a.tv/1.jpg"), hosts.order(imageCandidates("http://a.tv/1.jpg")))
        assertEquals("other hosts are untouched", listOf("https://b.tv/1.jpg", "http://b.tv/1.jpg"), hosts.order(imageCandidates("http://b.tv/1.jpg")))
    }

    @Test
    fun aMissingImageOverHttpsDoesNotTurnAHostToHttp() {
        hosts.worked("https://a.tv/1.jpg")
        hosts.failed("https://a.tv/404.jpg") // not there at all
        hosts.failed("http://a.tv/404.jpg")
        assertEquals(listOf("https://a.tv/2.jpg", "http://a.tv/2.jpg"), hosts.order(imageCandidates("http://a.tv/2.jpg")))
    }

    @Test
    fun httpsLinksAreLeftAsTheyAre() {
        hosts.failed("https://a.tv/1.jpg")
        hosts.worked("http://a.tv/1.jpg")
        assertEquals(listOf("https://a.tv/3.jpg"), hosts.order(imageCandidates("https://a.tv/3.jpg")))
    }
}

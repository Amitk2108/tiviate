package app.tiviate.player

import org.junit.Assert.assertEquals
import org.junit.Test

class UdpProxyTest {

    @Test
    fun multicastLinksGoThroughTheProxyOthersStayAsTheyAre() {
        assertEquals("http://192.168.1.1:4022/udp/239.1.1.1:1234", UdpProxy.rewrite("udp://@239.1.1.1:1234", "192.168.1.1:4022"))
        assertEquals("http://box:4022/rtp/239.1.1.2:5000", UdpProxy.rewrite("rtp://239.1.1.2:5000", "http://box:4022/"))
        assertEquals("http://h/live.m3u8", UdpProxy.rewrite("http://h/live.m3u8", "192.168.1.1:4022"))
        assertEquals("udp://@239.1.1.1:1234", UdpProxy.rewrite("udp://@239.1.1.1:1234", null))
        assertEquals("udp://@239.1.1.1:1234", UdpProxy.rewrite("udp://@239.1.1.1:1234", "  "))
    }
}

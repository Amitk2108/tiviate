package app.tiviate.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rewind live TV (Tevium idea, 0.7.4): a live MPEG-TS stream cut into HLS segments on the device. */
class TsSegmenterTest {
    /** The test stream: 12 s of 25 fps video, a keyframe every second (the emulator tests' HLS fixture, joined). */
    private val stream = (0..2).flatMap { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes().toList() }.toByteArray()

    private fun cut(data: ByteArray, chunk: Int): List<Pair<ByteArray, Long>> {
        val out = ArrayList<Pair<ByteArray, Long>>()
        val segmenter = TsSegmenter(targetUs = 2_000_000) { bytes, durationUs -> out += bytes to durationUs }
        var at = 0
        while (at < data.size) {
            val n = minOf(chunk, data.size - at)
            segmenter.write(data, at, n)
            at += n
        }
        return out
    }

    private fun pid(packet: ByteArray, at: Int) = ((packet[at + 1].toInt() and 0x1F) shl 8) or (packet[at + 2].toInt() and 0xFF)

    @Test
    fun aStreamIsCutAtKeyframesEveryTwoSecondsWithItsOwnTables() {
        val segments = cut(stream, chunk = 1_000) // any size: packets cross the writes
        assertEquals("12 s: five whole 2-second segments, the last 2 s still being filled", List(5) { 2_000_000L }, segments.map { it.second })
        for ((bytes, _) in segments) {
            assertEquals(0, bytes.size % 188)
            assertEquals("each starts with the PAT…", 0, pid(bytes, 0))
            assertEquals("…and the PMT, so it plays on its own", 4096, pid(bytes, 188))
            assertEquals("then the video, at a keyframe", 256, pid(bytes, 376))
            assertTrue((bytes[379].toInt() shr 5) and 1 == 1 && bytes[381].toInt() and 0x40 != 0)
        }
    }

    @Test
    fun aStreamJoinedMidPacketFindsItsFeet() {
        val joined = ByteArray(77) { 0x11 } + stream.copyOfRange(188 * 3 + 50, stream.size)
        val segments = cut(joined, chunk = 4_096)
        assertTrue(segments.isNotEmpty())
        assertTrue(segments.all { it.second == 2_000_000L && pid(it.first, 0) == 0 })
    }
}

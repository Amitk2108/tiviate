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
        val segmenter = TsSegmenter(targetUs = 2_000_000) { segment, durationUs -> out += segment.toByteArray() to durationUs }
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

    /**
     * Crash reports (0.8.0, Xiaomi MiTV, AZW GTKing): a table packet whose lengths point past its 188 bytes ended Rewind
     * live TV with ArrayIndexOutOfBounds. Such a packet is skipped, and the stream's good tables stay in use.
     */
    @Test
    fun aBrokenTablePacketIsSkipped() {
        val patAt = (0 until stream.size step 188).first { pid(stream, it) == 0 }
        val pmtPid = pid(stream, patAt + 188) // ffmpeg writes the PMT right after the PAT
        fun table(pid: Int, adaptation: Int?, pointer: Int) = ByteArray(188) { 0xFF.toByte() }.also { p ->
            p[0] = 0x47; p[1] = (0x40 or (pid shr 8)).toByte(); p[2] = pid.toByte()
            p[3] = (if (adaptation != null) 0x30 else 0x10).toByte()
            if (adaptation != null) p[4] = adaptation.toByte() else p[4] = pointer.toByte()
        }
        val brokenPmt = table(pmtPid, adaptation = null, pointer = 250) // its section would start past the packet
        val brokenPat = table(0, adaptation = 183, pointer = 0) // its adaptation field fills the packet
        val after = patAt + 188 * 2 // the PMT's pid is known from here on
        val withBroken = stream.copyOfRange(0, after) + brokenPmt + brokenPat + stream.copyOfRange(after, stream.size)
        val segments = cut(withBroken, chunk = 1_000)
        assertEquals(List(5) { 2_000_000L }, segments.map { it.second })
        assertTrue("each segment opens with the good PAT and PMT", segments.all { pid(it.first, 0) == 0 && pid(it.first, 188) == pmtPid && it.first[188 + 4].toInt() != 250.toByte().toInt() })
    }

    /**
     * Crash reports (0.9.7, Fire TV AFTKRT, again and again): a channel that marks only its first keyframe grew one segment
     * until the box ran out of memory. Past the size limit a segment ends at the next picture all the same.
     */
    @Test
    fun aChannelThatStopsMarkingKeyframesStillGetsSegmentsOfALimitedSize() {
        val video = 256
        var marked = false
        val unmarked = stream.copyOf()
        for (at in unmarked.indices step 188) {
            val adaptation = unmarked[at + 3].toInt() and 0x20 != 0
            if (pid(unmarked, at) != video || !adaptation || unmarked[at + 4].toInt() == 0 || unmarked[at + 5].toInt() and 0x40 == 0) continue
            if (marked) unmarked[at + 5] = (unmarked[at + 5].toInt() and 0x40.inv()).toByte() else marked = true
        }
        val limit = 60_000
        val out = ArrayList<Pair<ByteArray, Long>>()
        val segmenter = TsSegmenter(targetUs = 2_000_000, maxBytes = limit) { segment, durationUs -> out += segment.toByteArray() to durationUs }
        segmenter.write(unmarked, 0, unmarked.size)
        assertTrue("segments still come: ${out.size}", out.size >= 3)
        assertTrue("none grows past the limit by more than a picture's packets", out.all { it.first.size < limit + 64 * 1024 })
        assertTrue("each still opens with the tables", out.all { pid(it.first, 0) == 0 && it.second in 1..60_000_000L })
    }

    @Test
    fun aStreamJoinedMidPacketFindsItsFeet() {
        val joined = ByteArray(77) { 0x11 } + stream.copyOfRange(188 * 3 + 50, stream.size)
        val segments = cut(joined, chunk = 4_096)
        assertTrue(segments.isNotEmpty())
        assertTrue(segments.all { it.second == 2_000_000L && pid(it.first, 0) == 0 })
    }
}

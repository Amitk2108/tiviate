package app.tiviate.core.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DvbSubtitleParserTest {

    // ------------------------------------------------------------------
    // Synthetic EN 300 743 segments
    // ------------------------------------------------------------------

    private class BitWriter {
        private val bytes = ArrayList<Byte>()
        private var current = 0
        private var bits = 0

        fun write(value: Int, count: Int): BitWriter {
            for (i in count - 1 downTo 0) {
                current = (current shl 1) or ((value ushr i) and 1)
                bits++
                if (bits == 8) {
                    bytes.add(current.toByte())
                    current = 0
                    bits = 0
                }
            }
            return this
        }

        fun align(): BitWriter {
            if (bits != 0) write(0, 8 - bits)
            return this
        }

        fun toByteArray(): ByteArray {
            align()
            return bytes.toByteArray()
        }
    }

    private fun segment(type: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(6 + payload.size)
        out[0] = 0x0F
        out[1] = type.toByte()
        out[3] = 0x02 // page_id
        out[4] = (payload.size shr 8).toByte()
        out[5] = payload.size.toByte()
        payload.copyInto(out, 6)
        return out
    }

    private fun displayDefinition(width: Int, height: Int): ByteArray =
        segment(
            0x14,
            BitWriter()
                .write(0, 4) // version
                .write(0, 1) // no window
                .write(0, 3)
                .write(width - 1, 16)
                .write(height - 1, 16)
                .toByteArray(),
        )

    private fun pageComposition(timeout: Int, regions: List<Triple<Int, Int, Int>>): ByteArray {
        val writer = BitWriter()
            .write(timeout, 8)
            .write(0, 4) // version
            .write(1, 2) // acquisition point
            .write(0, 2)
        for ((id, x, y) in regions) {
            writer.write(id, 8).write(0, 8).write(x, 16).write(y, 16)
        }
        return segment(0x10, writer.toByteArray())
    }

    private fun region(
        id: Int,
        width: Int,
        height: Int,
        depth: Int,
        clutId: Int,
        background: Int,
        objects: List<Triple<Int, Int, Int>>,
    ): ByteArray {
        val writer = BitWriter()
            .write(id, 8)
            .write(0, 4) // version
            .write(1, 1) // fill
            .write(0, 3)
            .write(width, 16)
            .write(height, 16)
            .write(3, 3) // 8-bit CLUT compatibility
            .write(depth, 3)
            .write(0, 2)
            .write(clutId, 8)
            .write(background, 8) // 8-bit background code
            .write(0, 4)
            .write(0, 2)
            .write(0, 2)
        for ((objectId, x, y) in objects) {
            writer
                .write(objectId, 16)
                .write(0, 2) // type
                .write(0, 2) // provider
                .write(x, 12)
                .write(0, 4)
                .write(y, 12)
        }
        return segment(0x11, writer.toByteArray())
    }

    private fun clut(id: Int, entries: Map<Int, IntArray>): ByteArray {
        val writer = BitWriter().write(id, 8).write(0, 4).write(0, 4)
        for ((entryId, ycbcra) in entries) {
            writer
                .write(entryId, 8)
                .write(0, 1) // 2-bit flag
                .write(0, 1) // 4-bit flag
                .write(1, 1) // 8-bit flag
                .write(0, 4)
                .write(1, 1) // full range
                .write(ycbcra[0], 8)
                .write(ycbcra[1], 8)
                .write(ycbcra[2], 8)
                .write(ycbcra[3], 8)
        }
        return segment(0x12, writer.toByteArray())
    }

    /** 8-bit object whose top field is `lines`; the bottom field stays empty. */
    private fun object8(id: Int, lines: List<IntArray>): ByteArray {
        val field = BitWriter()
        for (line in lines) {
            field.write(0x12, 8) // 8-bit pixel string
            for (code in line) field.write(code, 8)
            field.write(0, 8).write(0, 1).write(0, 7) // end of string
            field.write(0xF0, 8)
        }
        val fieldBytes = field.toByteArray()
        val writer = BitWriter()
            .write(id, 16)
            .write(0, 4) // version
            .write(0, 2) // coding method: pixels
            .write(0, 2)
            .write(fieldBytes.size, 16)
            .write(0, 16) // no bottom field: top applies to both
        val header = writer.toByteArray()
        return segment(0x13, header + fieldBytes)
    }

    private fun end(): ByteArray = segment(0x80, ByteArray(0))

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var offset = 0
        for (part in parts) {
            part.copyInto(out, offset)
            offset += part.size
        }
        return out
    }

    // ------------------------------------------------------------------

    @Test
    fun composesAPageFromRegionsObjectsAndClut() {
        val parser = DvbSubtitleParser()
        val payload = concat(
            displayDefinition(100, 50),
            pageComposition(5, listOf(Triple(0, 10, 20))),
            region(0, 4, 2, depth = 3, clutId = 7, background = 1, objects = listOf(Triple(0x1234, 1, 0))),
            clut(7, mapOf(1 to intArrayOf(16, 128, 128, 0), 2 to intArrayOf(200, 90, 200, 0))),
            object8(0x1234, listOf(intArrayOf(2, 2))),
            end(),
        )
        val subtitle = parser.parse(payload)
        assertNotNull(subtitle)
        val bitmap = subtitle!!.bitmap
        assertEquals(100, bitmap.width)
        assertEquals(50, bitmap.height)
        assertEquals(5_000, subtitle.timeoutMs)
        val background = bitmap[10, 20]
        assertTrue("region fill should be opaque", (background ushr 24) != 0)
        val objectPixel = bitmap[11, 20]
        assertTrue("object pixel should differ from the background", objectPixel != background)
        assertEquals("outside the region stays transparent", 0, bitmap[0, 0])
        // With no bottom field, the spec says the top field applies to both.
        assertEquals("the object line repeats on the second row", objectPixel, bitmap[11, 21])
    }

    @Test
    fun emptyRegionListClearsThePage() {
        val parser = DvbSubtitleParser()
        val shown = parser.parse(
            concat(
                displayDefinition(64, 32),
                pageComposition(5, listOf(Triple(0, 0, 0))),
                region(0, 2, 1, depth = 3, clutId = 0, background = 1, objects = emptyList()),
                end(),
            ),
        )
        assertNotNull(shown)
        val cleared = parser.parse(concat(pageComposition(5, emptyList()), end()))
        assertNotNull(cleared)
        assertTrue("a PCS without regions clears the screen", cleared!!.bitmap.isBlank())
    }

    @Test
    fun keepsASegmentSplitAcrossPayloads() {
        val parser = DvbSubtitleParser()
        val full = concat(
            displayDefinition(32, 16),
            pageComposition(2, listOf(Triple(0, 0, 0))),
            region(0, 2, 1, depth = 3, clutId = 0, background = 1, objects = emptyList()),
            end(),
        )
        val cut = full.size - 4
        assertNull("incomplete display set yields no page", parser.parse(full.copyOfRange(0, cut)))
        val done = parser.parse(full.copyOfRange(cut, full.size))
        assertNotNull("the split segment is completed on the next payload", done)
    }

    @Test
    fun decodesTwoBitRunLengthCoding() {
        val parser = DvbSubtitleParser()
        // 2-bit object: one pixel of code 1, a run of 3 pixels of code 3, then two pixels of code 1.
        val field = BitWriter()
            .write(0x10, 8)
            .write(1, 2) // one pixel of code 1
            .write(0, 2).write(1, 1).write(0, 3).write(3, 2) // run of 3 of code 3
            .write(1, 2) // one pixel of code 1
            .write(0, 2).write(0, 1).write(0, 1).write(0, 2) // end of string
            .align() // 2-bit strings are byte-aligned before the next data_type
            .write(0xF0, 8)
        val fieldBytes = field.toByteArray()
        val ods = segment(
            0x13,
            BitWriter()
                .write(0x42, 16)
                .write(0, 4)
                .write(0, 2)
                .write(0, 2)
                .write(fieldBytes.size, 16)
                .write(0, 16)
                .toByteArray() + fieldBytes,
        )
        val payload = concat(
            displayDefinition(16, 8),
            pageComposition(1, listOf(Triple(0, 0, 0))),
            region(0, 8, 2, depth = 3, clutId = 0, background = 1, objects = listOf(Triple(0x42, 0, 0))),
            clut(0, mapOf(1 to intArrayOf(16, 128, 128, 0), 3 to intArrayOf(200, 128, 128, 0))),
            ods,
            end(),
        )
        val subtitle = parser.parse(payload)
        assertNotNull(subtitle)
        val bitmap = subtitle!!.bitmap
        val row = (0 until 8).map { bitmap[it, 0] }
        assertEquals("row=$row", bitmap[0, 0], bitmap[4, 1])
        assertEquals("row=$row", bitmap[1, 0], bitmap[2, 0])
        assertEquals("row=$row", bitmap[2, 0], bitmap[3, 0])
        assertTrue("row=$row", bitmap[2, 0] != bitmap[0, 0])
    }
}

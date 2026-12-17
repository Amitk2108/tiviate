package app.tiviate.core.subtitle

/**
 * DVB subtitles (ETSI EN 300 743): the bitmap subtitle format carried as its own
 * PID inside MPEG-TS streams.
 *
 * The parser is pure Kotlin and stateful across PES payloads: a display set may
 * be split over several transport packets, and page updates only carry what
 * changed, so regions, objects and CLUTs are kept between calls. Feed it the
 * samples produced by Media3's `DvbSubtitleReader` (which already strips the
 * `data_identifier` and `subtitle_stream_id`); it returns a [DvbSubtitle] each
 * time an end-of-display-set segment completes a page.
 */
class DvbSubtitleParser {

    private var displayWidth = DEFAULT_WIDTH
    private var displayHeight = DEFAULT_HEIGHT
    private var pageTimeoutSeconds = 60

    private val regions = HashMap<Int, Region>()
    private val objects = HashMap<Int, DvbObject>()
    private val cluts = HashMap<Int, HashMap<Int, Int>>()
    private var placements = LinkedHashMap<Int, Placement>()

    /** Bytes of a segment split across the previous PES payload. */
    private var leftover = ByteArray(0)

    /** Drop all page state (channel change, seek). */
    fun reset() {
        displayWidth = DEFAULT_WIDTH
        displayHeight = DEFAULT_HEIGHT
        pageTimeoutSeconds = 60
        regions.clear()
        objects.clear()
        cluts.clear()
        placements.clear()
        leftover = ByteArray(0)
    }

    /**
     * Feed one PES payload. Returns the composed page when this payload
     * completed a display set, or null while more data is needed.
     */
    fun parse(payload: ByteArray): DvbSubtitle? {
        val data = if (leftover.isEmpty()) payload else leftover + payload
        leftover = ByteArray(0)
        var result: DvbSubtitle? = null
        var i = 0
        while (i + SEGMENT_HEADER_SIZE <= data.size) {
            if ((data[i].toInt() and 0xFF) != SYNC_BYTE) {
                // data_identifier/stuffing or a lost segment: resync on the next sync byte
                i++
                continue
            }
            val type = data[i + 1].toInt() and 0xFF
            val length = ((data[i + 4].toInt() and 0xFF) shl 8) or (data[i + 5].toInt() and 0xFF)
            val start = i + SEGMENT_HEADER_SIZE
            val end = start + length
            if (end > data.size) {
                leftover = data.copyOfRange(i, data.size)
                break
            }
            when (type) {
                SEGMENT_PAGE_COMPOSITION -> pageComposition(data, start, end)
                SEGMENT_REGION_COMPOSITION -> regionComposition(data, start, end)
                SEGMENT_CLUT -> clutDefinition(data, start, end)
                SEGMENT_OBJECT -> objectData(data, start, end)
                SEGMENT_DISPLAY_DEFINITION -> displayDefinition(data, start, end)
                SEGMENT_END -> result = compose()
            }
            i = end
        }
        // A segment header (or payload) may continue in the next PES payload.
        if (i < data.size && result == null) {
            leftover = data.copyOfRange(i, data.size)
        }
        return result
    }

    // ------------------------------------------------------------------
    // Segments
    // ------------------------------------------------------------------

    private fun displayDefinition(data: ByteArray, start: Int, end: Int) {
        val reader = BitReader(data, start, end)
        reader.read(4) // dds_version_number
        val window = reader.read(1) == 1
        reader.read(3)
        val width = reader.read(16) + 1
        val height = reader.read(16) + 1
        if (width in 1..MAX_DIMENSION && height in 1..MAX_DIMENSION) {
            displayWidth = width
            displayHeight = height
        }
        if (window) reader.read(64) // display window bounds
    }

    private fun pageComposition(data: ByteArray, start: Int, end: Int) {
        val reader = BitReader(data, start, end)
        pageTimeoutSeconds = reader.read(8)
        reader.read(4) // page_version_number
        val pageState = reader.read(2)
        reader.read(2)
        if (pageState == PAGE_STATE_MODE_CHANGE) {
            placements = LinkedHashMap()
        }
        val next = LinkedHashMap<Int, Placement>()
        while (reader.left() >= 40) {
            val regionId = reader.read(8)
            reader.read(8)
            val x = reader.read(16)
            val y = reader.read(16)
            next[regionId] = Placement(x, y)
        }
        // An empty region list clears the page (a PCS with no regions is how
        // DVB encoders remove a subtitle).
        placements = next
    }

    private fun regionComposition(data: ByteArray, start: Int, end: Int) {
        val reader = BitReader(data, start, end)
        val regionId = reader.read(8)
        reader.read(4) // region_version_number
        val fill = reader.read(1)
        reader.read(3)
        val width = reader.read(16).coerceIn(1, MAX_DIMENSION)
        val height = reader.read(16).coerceIn(1, MAX_DIMENSION)
        reader.read(3) // region_level_of_compatibility
        val depth = when (reader.read(3)) {
            1 -> 2
            2 -> 4
            else -> 8
        }
        reader.read(2)
        val clutId = reader.read(8)
        val bg8 = reader.read(8)
        val bg4 = reader.read(4)
        val bg2 = reader.read(2)
        reader.read(2)
        val entries = ArrayList<RegionObject>()
        while (reader.left() >= 24) {
            val objectId = reader.read(16)
            val type = reader.read(2)
            reader.read(2)
            val x = reader.read(12)
            reader.read(4)
            val y = reader.read(12)
            if ((type == 1 || type == 2) && reader.left() >= 16) {
                reader.read(8) // foreground_pixel_code
                reader.read(8) // background_pixel_code
            }
            entries.add(RegionObject(objectId, x, y))
        }
        regions[regionId] = Region(
            width = width,
            height = height,
            depth = depth,
            clutId = clutId,
            fill = fill == 1,
            background = when (depth) {
                2 -> bg2
                4 -> bg4
                else -> bg8
            },
            objects = entries,
        )
    }

    private fun clutDefinition(data: ByteArray, start: Int, end: Int) {
        val reader = BitReader(data, start, end)
        val clutId = reader.read(8)
        reader.read(4) // CLUT_version_number
        reader.read(4)
        val entries = cluts.getOrPut(clutId) { HashMap() }
        while (reader.left() >= 16) {
            val entryId = reader.read(8)
            reader.read(1) // 2-bit/entry flag
            reader.read(1) // 4-bit/entry flag
            reader.read(1) // 8-bit/entry flag
            reader.read(4)
            val fullRange = reader.read(1) == 1
            val y: Int
            val cr: Int
            val cb: Int
            val t: Int
            if (fullRange) {
                y = reader.read(8)
                cr = reader.read(8)
                cb = reader.read(8)
                t = reader.read(8)
            } else {
                y = reader.read(6) shl 2
                cr = reader.read(4) shl 4
                cb = reader.read(4) shl 4
                t = reader.read(2) shl 6
            }
            entries[entryId] = ycbcraToArgb(y, cr, cb, t)
        }
    }

    private fun objectData(data: ByteArray, start: Int, end: Int) {
        val reader = BitReader(data, start, end)
        val objectId = reader.read(16)
        reader.read(4) // object_version_number
        val codingMethod = reader.read(2)
        reader.read(2) // non_modifying_colour_flag + reserved
        if (codingMethod != 0) return // character-coded objects are not rendered
        val topLength = reader.read(16)
        val bottomLength = reader.read(16)
        val top = objectField(reader, topLength)
        val bottom = if (bottomLength > 0) objectField(reader, bottomLength) else emptyList()
        objects[objectId] = DvbObject(top, bottom)
    }

    /** Decode one field of an object into lines of (mapped) pixel codes. */
    private fun objectField(reader: BitReader, lengthBytes: Int): List<IntArray> {
        val end = reader.bitPosition + lengthBytes * 8
        val lines = ArrayList<IntArray>()
        var line = ArrayList<Int>()
        var map2to4: IntArray? = null
        var map2to8: IntArray? = null
        var map4to8: IntArray? = null
        while (reader.bitPosition < end && reader.left() > 0) {
            when (reader.read(8)) {
                0x10 -> {
                    pixelString(reader, 2, line)
                    reader.align()
                }
                0x11 -> {
                    pixelString(reader, 4, line)
                    reader.align()
                }
                0x12 -> pixelString(reader, 8, line)
                0x20 -> map2to4 = IntArray(4) { reader.read(4) }
                0x21 -> map2to8 = IntArray(4) { reader.read(8) }
                0x22 -> map4to8 = IntArray(16) { reader.read(8) }
                0xF0 -> {
                    lines.add(line.toIntArray())
                    line = ArrayList()
                }
                else -> return lines
            }
        }
        if (line.isNotEmpty()) lines.add(line.toIntArray())
        // Normalize codes to a single 8-bit CLUT index space.
        val to8From2 = map2to8
        val to4From2 = map2to4
        val to8From4 = map4to8
        return lines.map { raw ->
            IntArray(raw.size) { i ->
                val code = raw[i]
                when {
                    to8From2 != null && code < 4 -> to8From2[code]
                    to4From2 != null && code < 4 -> to4From2[code]
                    to8From4 != null && code < 16 -> to8From4[code]
                    else -> code
                }
            }
        }
    }

    /** Decode run-length coded pixels of one line into [out]. */
    private fun pixelString(reader: BitReader, bitsPerPixel: Int, out: MutableList<Int>) {
        while (true) {
            val code = reader.read(bitsPerPixel)
            if (code != 0) {
                out.add(code)
                continue
            }
            when (bitsPerPixel) {
                2 -> when (reader.read(1)) {
                    1 -> {
                        val run = reader.read(3) + 3
                        val value = reader.read(2)
                        repeat(run) { out.add(value) }
                    }
                    else -> when (reader.read(1)) {
                        1 -> out.add(0)
                        else -> when (reader.read(2)) {
                            0 -> return
                            1 -> { out.add(0); out.add(0) }
                            2 -> {
                                val run = reader.read(4) + 12
                                val value = reader.read(2)
                                repeat(run) { out.add(value) }
                            }
                            else -> {
                                val run = reader.read(8) + 29
                                val value = reader.read(2)
                                repeat(run) { out.add(value) }
                            }
                        }
                    }
                }
                4 -> when (reader.read(1)) {
                    0 -> {
                        val next = reader.read(3)
                        if (next == 0) return
                        repeat(next + 2) { out.add(0) }
                    }
                    else -> when (reader.read(1)) {
                        0 -> {
                            val run = reader.read(2) + 4
                            val value = reader.read(4)
                            repeat(run) { out.add(value) }
                        }
                        else -> when (reader.read(2)) {
                            0 -> out.add(0)
                            1 -> { out.add(0); out.add(0) }
                            2 -> {
                                val run = reader.read(4) + 9
                                val value = reader.read(4)
                                repeat(run) { out.add(value) }
                            }
                            else -> {
                                val run = reader.read(8) + 25
                                val value = reader.read(4)
                                repeat(run) { out.add(value) }
                            }
                        }
                    }
                }
                else -> when (reader.read(1)) {
                    0 -> {
                        val run = reader.read(7)
                        if (run == 0) return
                        repeat(run) { out.add(0) }
                    }
                    else -> {
                        val run = reader.read(7)
                        val value = reader.read(8)
                        repeat(run) { out.add(value) }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Composition
    // ------------------------------------------------------------------

    private fun compose(): DvbSubtitle {
        val width = displayWidth
        val height = displayHeight
        val page = IntArray(width * height)
        for ((regionId, place) in placements) {
            val region = regions[regionId] ?: continue
            val canvas = composeRegion(region)
            blit(page, width, height, canvas, region.width, region.height, place.x, place.y)
        }
        return DvbSubtitle(DvbBitmap(width, height, page), pageTimeoutSeconds * 1000L)
    }

    private fun composeRegion(region: Region): IntArray {
        val width = region.width
        val height = region.height
        val canvas = IntArray(width * height)
        if (region.fill) {
            canvas.fill(clutColor(region.clutId, region.background))
        }
        for (entry in region.objects) {
            val obj = objects[entry.objectId] ?: continue
            val lines = interleavedLines(obj)
            for ((y, line) in lines.withIndex()) {
                val py = entry.y + y
                if (py >= height) break
                for ((x, code) in line.withIndex()) {
                    if (code == 0) continue
                    val px = entry.x + x
                    if (px >= width) break
                    canvas[py * width + px] = clutColor(region.clutId, code)
                }
            }
        }
        return canvas
    }

    /** Top field lines are even rows, bottom field lines odd rows. */
    private fun interleavedLines(obj: DvbObject): List<IntArray> {
        val top = obj.top
        val bottom = obj.bottom.ifEmpty { top }
        val out = ArrayList<IntArray>(top.size + bottom.size)
        val max = maxOf(top.size, bottom.size)
        for (i in 0 until max) {
            if (i < top.size) out.add(top[i])
            if (i < bottom.size) out.add(bottom[i])
        }
        return out
    }

    private fun clutColor(clutId: Int, code: Int): Int {
        cluts[clutId]?.get(code)?.let { return it }
        return DEFAULT_CLUT.getOrElse(code) { 0 }
    }

    private fun blit(
        page: IntArray,
        pageWidth: Int,
        pageHeight: Int,
        canvas: IntArray,
        width: Int,
        height: Int,
        x: Int,
        y: Int,
    ) {
        for (row in 0 until height) {
            val py = y + row
            if (py >= pageHeight) break
            for (col in 0 until width) {
                val px = x + col
                if (px >= pageWidth) break
                page[py * pageWidth + px] = canvas[row * width + col]
            }
        }
    }

    private fun ycbcraToArgb(y: Int, cr: Int, cb: Int, t: Int): Int {
        if (y == 0) return 0 // fully transparent
        val r = (y + 1.402 * (cr - 128)).toInt().coerceIn(0, 255)
        val g = (y - 0.344136 * (cb - 128) - 0.714136 * (cr - 128)).toInt().coerceIn(0, 255)
        val b = (y + 1.772 * (cb - 128)).toInt().coerceIn(0, 255)
        val a = (255 - t).coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private class Placement(val x: Int, val y: Int)

    private class Region(
        val width: Int,
        val height: Int,
        val depth: Int,
        val clutId: Int,
        val fill: Boolean,
        val background: Int,
        val objects: List<RegionObject>,
    )

    private class RegionObject(val objectId: Int, val x: Int, val y: Int)

    private class DvbObject(val top: List<IntArray>, val bottom: List<IntArray>)

    /** MSB-first bit reader bounded to one segment payload. */
    private class BitReader(private val data: ByteArray, start: Int, private val end: Int) {
        var bitPosition = start * 8
            private set

        fun read(count: Int): Int {
            var value = 0
            repeat(count) {
                value = (value shl 1) or bit(bitPosition)
                bitPosition++
            }
            return value
        }

        fun left(): Int = end * 8 - bitPosition

        fun align() {
            bitPosition = (bitPosition + 7) and 7.inv()
        }

        private fun bit(position: Int): Int {
            if (position >= end * 8) return 0
            val byte = data[position ushr 3].toInt()
            return (byte ushr (7 - (position and 7))) and 1
        }
    }

    companion object {
        private const val SYNC_BYTE = 0x0F
        private const val SEGMENT_HEADER_SIZE = 6
        private const val SEGMENT_PAGE_COMPOSITION = 0x10
        private const val SEGMENT_REGION_COMPOSITION = 0x11
        private const val SEGMENT_CLUT = 0x12
        private const val SEGMENT_OBJECT = 0x13
        private const val SEGMENT_DISPLAY_DEFINITION = 0x14
        private const val SEGMENT_END = 0x80
        private const val PAGE_STATE_MODE_CHANGE = 2
        private const val DEFAULT_WIDTH = 720
        private const val DEFAULT_HEIGHT = 576
        private const val MAX_DIMENSION = 4096

        /** Default CLUT entries defined by EN 300 743 clause 10. */
        private val DEFAULT_CLUT = intArrayOf(
            0x00000000, 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF808080.toInt(),
            0xFF800000.toInt(), 0xFF008000.toInt(), 0xFF000080.toInt(), 0xFF808000.toInt(),
            0xFF800080.toInt(), 0xFF008080.toInt(), 0xFFC0C0C0.toInt(), 0xFF400000.toInt(),
            0xFF004000.toInt(), 0xFF000040.toInt(), 0xFF404000.toInt(), 0xFF004040.toInt(),
        )
    }
}

/** ARGB bitmap produced from a DVB subtitle page. */
class DvbBitmap(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width > 0 && height > 0) { "empty bitmap" }
        require(argb.size == width * height) { "pixel count mismatch" }
    }

    fun isBlank(): Boolean = argb.all { (it ushr 24) == 0 }

    operator fun get(x: Int, y: Int): Int = argb[y * width + x]
}

/** One completed display set: the composed page and its on-screen timeout. */
data class DvbSubtitle(val bitmap: DvbBitmap, val timeoutMs: Long)

package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every recording gets a file of its own, with a name every file system accepts (at most 255 bytes). */
class RecordingFileNameTest {

    /** #105 (Denio-7): an archive download stops after twice the programme plus 10 minutes, at most a day (as IPTVnator). */
    @Test
    fun anArchiveDownloadHasATimeLimit() {
        assertEquals(2 * 3_600_000L + 600_000L, Recordings.archiveTimeLimitMs(0, 3_600_000))
        assertEquals("at most a day", 24 * 3_600_000L, Recordings.archiveTimeLimitMs(0, 20 * 3_600_000L))
        assertEquals("a programme without a length", 600_000L, Recordings.archiveTimeLimitMs(5, 5))
    }

    /** Discussion #180: a recordings folder on a FAT32 drive (files stop at 4 GB) is found in the system's mount list. */
    @Test
    fun aFat32DriveIsFoundInTheMountList() {
        val mounts = listOf(
            "/dev/block/dm-5 /data ext4 rw,seclabel 0 0",
            "/dev/block/vold/public:8,1 /mnt/media_rw/1A2B-3C4D vfat rw,dirsync,nosuid 0 0",
            "/mnt/media_rw/1A2B-3C4D /storage/1A2B-3C4D sdcardfs rw,nosuid 0 0",
            "/dev/block/vold/public:8,17 /mnt/media_rw/5E6F-7A8B exfat rw 0 0",
        ).joinToString("\n")
        val tail = "/Android/data/app.tiviate/files/Movies"
        assertTrue("a USB stick in FAT32, seen through /storage", Recordings.fat32("/storage/1A2B-3C4D$tail", mounts))
        assertTrue("the same, by its own mount point", Recordings.fat32("/mnt/media_rw/1A2B-3C4D$tail", mounts))
        assertTrue("exFAT has no 4 GB limit", !Recordings.fat32("/storage/5E6F-7A8B$tail", mounts))
        assertTrue("the device itself", !Recordings.fat32("/storage/emulated/0$tail", mounts))
    }
    private val start = 1_790_000_000_000L
    private fun rec(id: Long, title: String, channel: String = "News") =
        RecordingEntity(id = id, playlistId = 1, stableKey = "k", channelName = channel, title = title, startMs = start, stopMs = start, status = RecordingStatus.SCHEDULED)

    /** The longest extension a recording or a download is saved with. */
    private fun fits(name: String) = "$name.mpeg".toByteArray(Charsets.UTF_8).size <= 255

    @Test
    fun recordingTheSameProgrammeTwiceInAMinuteMakesTwoFiles() {
        assertNotEquals(Recordings.fileName(rec(1, "News at Ten")), Recordings.fileName(rec(2, "News at Ten")))
    }

    @Test
    fun episodesOfASeriesWithALongNameGetAFileEach() {
        val series = "The Extraordinarily Long Adventures of a Very Patient Detective and Her Many Friends ".repeat(3)
        val names = (1..3).map { Recordings.fileName(rec(10L + it, "S01E0$it", channel = series)) }
        assertEquals(3, names.toSet().size)
        assertTrue(names.all(::fits))
        assertTrue("the episode still shows", names.withIndex().all { (i, name) -> name.contains("S01E0${i + 1}") })
    }

    @Test
    fun longTitlesInOtherScriptsStayUnder255Bytes() {
        val thai = "ข่าวภาคค่ำประจำวัน".repeat(10)
        val emoji = "🎬".repeat(150) // a pair of UTF-16 chars each: the cut never splits one
        listOf(thai, "東京ニュース特集".repeat(20), "समाचार".repeat(30), emoji).forEach { title ->
            val name = Recordings.fileName(rec(7, title))
            assertTrue(name, fits(name))
            assertEquals("no half of a pair is left", name, String(name.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
        }
    }

    @Test
    fun aShortNameIsKeptWhole() {
        val name = Recordings.fileName(rec(42, "News at Ten: Late/Edition"))
        assertTrue(name, name.startsWith("News - News at Ten_ Late_Edition - "))
        assertTrue(name, name.endsWith("(42)"))
    }
}

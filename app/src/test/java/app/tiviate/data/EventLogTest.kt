package app.tiviate.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventLogTest {

    /** Owner (4 Dec 2026): a report must say what Tiviate did, without logins; the system log had only window noise. */
    @Test
    fun eventsAreKeptWithoutLoginsAndTheOldestGoFirst() {
        val dir = java.nio.file.Files.createTempDirectory("events").toFile()
        try {
            val log = EventLog(dir, maxBytes = 2_000)
            log.add("Archive", "3 links: index.m3u8?utc=1795165200&lutc=1795172400, http://me:secret@prov.tv/live/me/secret/1.ts")
            val text = log.text()
            assertTrue(text, "Archive: 3 links: index.m3u8?utc=1795165200&lutc=1795172400" in text)
            assertFalse("no login: $text", "secret" in text)
            repeat(200) { log.add("Player", "line $it") }
            val kept = log.text()
            assertTrue("bounded: ${kept.length}", File(dir, "events.log").length() <= 2_000)
            assertTrue("the newest stay", "line 199" in kept)
            assertFalse("the oldest go", "Archive:" in kept)
            assertEquals("whole lines only", "", kept.lines().first { it.isNotEmpty() }.substringBefore(" ").filter { !it.isDigit() && it != '-' })
        } finally {
            dir.deleteRecursively()
        }
    }
}

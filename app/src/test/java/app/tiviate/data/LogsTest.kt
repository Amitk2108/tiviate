package app.tiviate.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogsTest {

    @Test
    fun logsKeepOnlyServersAndMaskLogins() {
        val line = "E/Player: failed http://me:secret@prov.tv:8080/live/me/secret/12.ts?token=abc and get.php?username=me&password=secret mac=00:1A:79:00:00:01"
        val cleaned = Logs.clean(line)
        assertEquals("E/Player: failed http://prov.tv:8080/… and get.php?username=•••&password=••• mac=•••", cleaned)
        assertFalse("secret" in cleaned)
    }

    /** GitHub #31/#47: the log names each archive form tried, by its file and times only, never the server, path or a login. */
    @Test
    fun anArchiveLinkIsLoggedByItsFormOnly() {
        assertEquals("index.m3u8?utc=1795165200&lutc=1795172400", Logs.archiveForm("http://h.tv/iptv/T0K3N/106/index.m3u8?utc=1795165200&lutc=1795172400"))
        assertEquals("archive-1795165200-1800.m3u8?token=•••", Logs.archiveForm("http://u:p@fs.tv/ch1/archive-1795165200-1800.m3u8?token=abc"))
        assertEquals("antik_archive.php?channel=•••&utc=1795165200&duration=1800", Logs.archiveForm("http://46.0.0.1/antik_archive.php?channel=ns1&utc=1795165200&duration=1800"))
        assertEquals("12.ts?playseek=20261023120000-20261023130000", Logs.archiveForm("http://cdn/PLTV/8/224/12.ts?playseek=20261023120000-20261023130000"))
    }

    /** Crash reports with nothing in them (0.8.0): a crash file left empty (its write cut off) is no crash. */
    @Test
    fun anEmptyCrashFileIsNoCrash() {
        val dir = java.nio.file.Files.createTempDirectory("crash").toFile()
        try {
            Logs.keepCrash(dir, IllegalStateException("x"), version = "0.8.0", atMs = 0)
            dir.listFiles()!!.single().writeText("  \n")
            org.junit.Assert.assertNull(Logs.lastCrash(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** imd-tv idea (0.7.4): a crash is kept for the next Send logs, without the logins its message may carry. */
    @Test
    fun aCrashIsKeptForTheNextSendLogsWithoutLogins() {
        val dir = java.nio.file.Files.createTempDirectory("crash").toFile()
        try {
            val crash = IllegalStateException("Could not open http://u:p@host:8080/live/user/pass/1.ts?password=secret")
            Logs.keepCrash(dir, crash, version = "0.7.4", atMs = 0)
            val kept = Logs.lastCrash(dir)!!
            org.junit.Assert.assertTrue(kept, "IllegalStateException" in kept && "0.7.4" in kept && "at app.tiviate" in kept)
            org.junit.Assert.assertTrue("how full the heap was (Fire TV reports 280, 289): $kept", Regex("""heap \d+ of \d+ MB""").containsMatchIn(kept))
            org.junit.Assert.assertTrue("no login in it: $kept", "secret" !in kept && "u:p@" !in kept && "/live/user/pass" !in kept)
            org.junit.Assert.assertNull("only the next Send logs gets it", Logs.lastCrash(dir).also { Logs.forgetCrash(dir) }.let { Logs.lastCrash(dir) })
        } finally {
            dir.deleteRecursively()
        }
    }
}

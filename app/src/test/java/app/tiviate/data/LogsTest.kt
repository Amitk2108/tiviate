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

    /** imd-tv idea (0.7.4): a crash is kept for the next Send logs, without the logins its message may carry. */
    @Test
    fun aCrashIsKeptForTheNextSendLogsWithoutLogins() {
        val dir = java.nio.file.Files.createTempDirectory("crash").toFile()
        try {
            val crash = IllegalStateException("Could not open http://u:p@host:8080/live/user/pass/1.ts?password=secret")
            Logs.keepCrash(dir, crash, version = "0.7.4", atMs = 0)
            val kept = Logs.lastCrash(dir)!!
            org.junit.Assert.assertTrue(kept, "IllegalStateException" in kept && "0.7.4" in kept && "at app.tiviate" in kept)
            org.junit.Assert.assertTrue("no login in it: $kept", "secret" !in kept && "u:p@" !in kept && "/live/user/pass" !in kept)
            org.junit.Assert.assertNull("only the next Send logs gets it", Logs.lastCrash(dir).also { Logs.forgetCrash(dir) }.let { Logs.lastCrash(dir) })
        } finally {
            dir.deleteRecursively()
        }
    }
}

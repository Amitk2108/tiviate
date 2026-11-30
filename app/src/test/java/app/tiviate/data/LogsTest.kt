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
}

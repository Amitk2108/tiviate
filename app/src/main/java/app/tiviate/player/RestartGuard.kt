package app.tiviate.player

import java.io.File
import java.util.concurrent.Executors

/**
 * Discussion #224 (Christian3x, an X96 box): changing between American and European channels brought the whole box down, and the
 * log's last lines went with it. A note is on the disk while a channel starts; found at the next start, with the device
 * restarted in between, it says what was changing. [boots]: how often the device has started.
 */
class RestartGuard(private val file: File, private val boots: () -> Int) {
    private val disk = Executors.newSingleThreadExecutor()
    private var open = false

    /** A channel starts. */
    fun changing(what: String) {
        open = true
        val boot = boots()
        disk.execute { runCatching { file.outputStream().use { it.write("$boot\n$what".toByteArray()); it.fd.sync() } } }
    }

    /** It has played for a while, or was stopped. */
    fun steady() {
        if (!open) return
        open = false
        disk.execute { file.delete() }
    }

    /** At start: what was changing when the device restarted, or null when it didn't. */
    fun restartedDuring(): String? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        file.delete()
        val boot = text.substringBefore('\n').toIntOrNull() ?: return null
        return text.substringAfter('\n').takeIf { boot != boots() }
    }

    companion object {
        /** A channel that played this long didn't bring the device down. */
        const val STEADY_MS = 15_000L
        /** Twice within this time is no power cut. */
        const val AGAIN_MS = 3_600_000L
    }
}

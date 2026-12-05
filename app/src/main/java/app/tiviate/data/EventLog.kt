package app.tiviate.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tiviate's own short diary for bug reports (owner, 4 Dec 2026): what played, which archive links were tried and what
 * the servers answered, syncs and errors. A phone's system log kept only minutes of window noise (GitHub #31), so a
 * report needs this. It stays on the device; logins and link paths are taken out as each line is written.
 */
class EventLog(private val dir: File, private val maxBytes: Long = 300_000L) {

    @Synchronized
    fun add(area: String, message: String) {
        runCatching {
            val file = File(dir, FILE)
            // Past the limit, the older half goes (whole lines only).
            if (file.length() > maxBytes / 2) file.writeText(file.readText().takeLast((maxBytes / 4).toInt()).substringAfter('\n'))
            file.appendText("${STAMP.get()!!.format(Date())} $area: ${Logs.clean(message).replace('\n', ' ')}\n")
        }
    }

    @Synchronized
    fun text(): String = File(dir, FILE).takeIf { it.exists() }?.readText().orEmpty()

    companion object {
        private const val FILE = "events.log"
        private val STAMP = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US) }

        @Volatile private var current: EventLog? = null

        fun init(context: Context) { current = EventLog(context.filesDir) }

        /** Writes down what happened, in the app's diary and the system log. */
        fun note(area: String, message: String) {
            android.util.Log.i("Tiviate", "$area: $message")
            current?.add(area, message)
        }

        fun text(): String = current?.text().orEmpty()

        /** Where [problem] reports go (set at start: sent when the viewer turned automatic reports on). */
        @Volatile var onProblem: ((String) -> Unit)? = null

        /** Something that shouldn't happen, written down and, when the viewer allows it, reported (owner, 5 Dec 2026). */
        fun problem(area: String, message: String) {
            note(area, "PROBLEM $message")
            onProblem?.invoke("$area: $message")
        }
    }
}

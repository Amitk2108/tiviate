package app.tiviate.data

/** "Programmes you watched" (Search): a programme watched for a minute or more, newest first. */
data class WatchedProgramme(val startMs: Long, val stopMs: Long, val playlistId: Long, val key: String, val channel: String, val title: String) {
    fun encode(): String = listOf(startMs, stopMs, playlistId, key, channel.clean(), title.clean()).joinToString(FIELD)

    companion object {
        private const val FIELD = "\u001E"
        private fun String.clean() = replace(Regex("[\u001E\u001F]"), " ")
        fun decode(s: String): WatchedProgramme? = s.split(FIELD).takeIf { it.size == 6 }?.let { p ->
            runCatching { WatchedProgramme(p[0].toLong(), p[1].toLong(), p[2].toLong(), p[3], p[4], p[5]) }.getOrNull()
        }
    }
}

const val MAX_PROGRAMME_HISTORY = 30

/** [p] first in the history (once per channel and start time); the oldest past [MAX_PROGRAMME_HISTORY] go. */
fun rememberProgramme(history: List<String>, p: WatchedProgramme): List<String> =
    (listOf(p.encode()) + history.filterNot { e -> WatchedProgramme.decode(e)?.let { it.playlistId == p.playlistId && it.key == p.key && it.startMs == p.startMs } ?: true })
        .take(MAX_PROGRAMME_HISTORY)

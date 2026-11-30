package app.tiviate.data

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import app.tiviate.BuildConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "Send logs" (Settings → About): Tiviate's own recent log as a text file, with logins taken out, to attach to a bug report. */
object Logs {
    private val USER_INFO = Regex("""(://)[^/\s@"'<>]+@""")
    private val LINK = Regex("""\b([a-z][a-z0-9+.-]*://[^/\s"'<>?#]+)[^\s"'<>]*""", RegexOption.IGNORE_CASE)
    private val SECRET = Regex("""(?i)\b(user(?:name)?|pass(?:word)?|mac|token|key)=([^&\s"'<>]+)""")

    /** Links keep only their scheme and server (paths and queries can hold a login); `password=…`-style values are masked. */
    fun clean(text: String): String = text
        .replace(USER_INFO, "$1")
        .replace(LINK, "$1/…")
        .replace(SECRET, "$1=•••")

    /** Opens the share sheet with the log; false when the log couldn't be written or nothing can receive it. */
    suspend fun share(context: Context): Boolean {
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val log = ProcessBuilder("logcat", "-d", "-v", "time", "--pid=${android.os.Process.myPid()}")
                    .redirectErrorStream(true).start().inputStream.bufferedReader().use { it.readText() }
                File(context.cacheDir, "logs").apply { mkdirs() }.resolve("tiviate-log.txt").apply {
                    writeText("Tiviate ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}\n\n" + clean(log).takeLast(500_000))
                }
            }.getOrNull()
        } ?: return false
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Tiviate log").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
}

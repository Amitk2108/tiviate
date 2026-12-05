package app.tiviate

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * GitHub #55: archive playback closed Tiviate on Android 7 boxes (Amlogic TX9S, Formuler Z8 Pro): java.time only came
 * with Android 8, and Tiviate runs from Android 7 without desugaring. App and core code use java.util time instead.
 */
class NoJavaTimeTest {

    @Test
    fun noCodeUsesJavaTime() {
        val roots = listOf(File("src/main/java"), File("../core/src/main/kotlin"))
        val uses = roots.filter { it.isDirectory }.flatMap { root ->
            root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                .filter { f -> f.readLines().any { line -> JAVA_TIME.containsMatchIn(line) && !line.trimStart().startsWith("*") && !line.trimStart().startsWith("//") } }
                .map { it.relativeTo(root).path.replace('\\', '/') }
        }
        assertEquals(emptyList<String>(), uses.sorted())
    }

    private companion object {
        // java.time and java.util.Base64 came with Android 8 (API 26); Base64 would crash ClearKey channels there too.
        val JAVA_TIME = Regex("""\bjava\.time\.\w|\bjava\.util\.Base64\b""")
    }
}

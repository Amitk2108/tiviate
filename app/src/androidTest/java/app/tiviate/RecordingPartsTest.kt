package app.tiviate

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.record.StreamRecorder
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Discussion #180: on a FAT32 drive (files stop at 4 GB) a plain channel is recorded in parts in a folder, with a list
 * that plays them as one recording. Recorded here at the channel's own speed, in parts much smaller than real ones.
 */
@RunWith(AndroidJUnit4::class)
class RecordingPartsTest {

    private val fixtures = FixtureServer().start()
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val dir = File(ApplicationProvider.getApplicationContext<TiviateApp>().cacheDir, "parts-test")

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.player.stopVod() }
        dir.deleteRecursively()
        fixtures.shutdown()
    }

    @Test
    fun aRecordingKeptInPartsPlaysAsOne() {
        dir.deleteRecursively()
        dir.mkdirs()
        val master = File(dir, StreamRecorder.LIST)
        runBlocking {
            StreamRecorder(graph.http, partBytes = 188L * 500).record(
                fixtures.url("/live/slow/1.ts"), "Tiviate-test", emptyMap(), System.currentTimeMillis() + 13_000,
                open = { error("kept as one file") }, openMaster = { master }, folder = true,
            )
        }
        val parts = dir.listFiles().orEmpty().filter { it.extension == "ts" }
        assertTrue("several parts: ${parts.map { it.name }}", parts.size >= 3)
        assertTrue(master.readText(), master.readText().endsWith("#EXT-X-ENDLIST\n"))

        InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.player.playVod("file://${master.path}", "recording:parts", 0, null) }
        val engine = graph.player.engine
        val deadline = System.currentTimeMillis() + 20_000
        var position = 0L
        // Past 6 s it has gone from one part into the next.
        while (System.currentTimeMillis() < deadline && position < 6_000) {
            Thread.sleep(250)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { position = engine.player.currentPosition }
        }
        assertTrue("played on across the parts ($position ms; ${engine.state.value.error})", position >= 6_000)
    }
}

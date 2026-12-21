package app.tiviate

import android.util.Log
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reports 255–295 (Fire TV Stick 4K Max, a 384 MB heap): out of memory after hours of fast zapping with a guide of
 * 100,000 programmes updated in between. The heap must come back to where it was after the same on the emulator.
 */
@RunWith(AndroidJUnit4::class)
class MemoryTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    /** The lowest of a few readings after collecting: one reading still held garbage (54 MB, then 36 MB a second later). */
    private fun usedMb(): Long = (1..4).minOf {
        Runtime.getRuntime().gc(); System.runFinalization(); Thread.sleep(400)
        Runtime.getRuntime().let { r -> (r.totalMemory() - r.freeMemory()) / MB }
    }

    @Test
    fun zappingThroughABigListWithABigGuideKeepsTheHeapFlat() {
        fixtures = FixtureServer().start()
        val id = runBlocking {
            graph.playlists.addM3uUrl("Big guide", fixtures.url("/bigts.m3u"), null, null).also { id ->
                graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
                graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(30_000) { graph.player.engine.state.value.isPlaying }
        val channels = runBlocking { graph.db.channels().allInPlaylist(id) }
        // Warm up: the first zaps load code and caches that stay for good.
        fun zap(times: Int, from: Int) = repeat(times) { k ->
            InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.player.tune(channels[(from + k) % channels.size], null) }
            Thread.sleep(250)
        }
        zap(20, 0)
        val start = usedMb()
        var peak = 0L
        val sampler = Thread {
            while (!Thread.currentThread().isInterrupted) {
                peak = maxOf(peak, Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / MB })
                try { Thread.sleep(100) } catch (_: InterruptedException) { break }
            }
        }.apply { start() }
        fun note(phase: String) = Log.i("MemoryTest", "$phase: heap after GC ${usedMb()} MB")
        note("start")
        dump("early")
        zap(150, 20)
        note("after 150 zaps")
        // A guide update in the middle, as the Fire TV made every hour or so while zapping.
        val update = Thread { runBlocking { graph.playlists.refreshGuide(id) } }.apply { start() }
        zap(150, 170)
        update.join(180_000)
        note("after 150 more zaps and a guide update")
        zap(150, 320)
        sampler.interrupt()
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        note("after 150 more zaps")
        dump("late")
        val end = usedMb()
        val limit = Runtime.getRuntime().maxMemory() / MB
        Log.i("MemoryTest", "heap after GC $start MB -> $end MB, peak $peak MB, limit $limit MB")
        // Heap dumps of this run showed no growth at all; a leak like the Fire TV's would be far above this.
        assertTrue("the heap grew from $start to $end MB", end - start < 40)
        assertTrue("the peak, $peak MB, came near the limit of $limit MB", peak < limit * 6 / 10)
    }

    /** With -e heapdump true: heap dumps in /data/local/tmp, to compare what stays between two moments. */
    private fun dump(name: String) {
        if (InstrumentationRegistry.getArguments().getString("heapdump") != "true") return
        repeat(3) { Runtime.getRuntime().gc(); System.runFinalization(); Thread.sleep(300) }
        // As the shell, outside the app's data, which the test orchestrator clears after each test.
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("am dumpheap ${android.os.Process.myPid()} /data/local/tmp/$name.hprof").close()
        Thread.sleep(15_000)
    }

    private companion object { const val MB = 1024L * 1024L }
}

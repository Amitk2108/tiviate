package app.tiviate

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #238: a channel whose list gives its parts more time than they hold stopped once the difference filled the buffer. */
@RunWith(AndroidJUnit4::class)
class ShortPartsTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val fixtures = FixtureServer().start()

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { app.graph.player.stopVod() }
        fixtures.shutdown()
    }

    @Test
    fun itPlaysOnPastTheTimeTheListPromised() {
        instrumentation.runOnMainSync { app.graph.player.playVod(fixtures.url("/short/index.m3u8"), "test:short", 0, null) }
        val player = app.graph.player.engine.player
        val deadline = SystemClock.elapsedRealtime() + 40_000
        var position = 0L
        var movedAt = 0L
        var longestStop = 0L
        while (SystemClock.elapsedRealtime() < deadline && position < 20_000) {
            Thread.sleep(100)
            var now = 0L
            instrumentation.runOnMainSync { now = player.currentPosition }
            val clock = SystemClock.elapsedRealtime()
            if (now - position >= 50) { position = now; movedAt = clock }
            else if (position > 0) longestStop = maxOf(longestStop, clock - movedAt)
        }
        // Ten parts are 40 s by the list, all the buffer wants, and 10 s in truth.
        assertTrue("reached $position ms", position >= 20_000)
        assertTrue("stood still for $longestStop ms", longestStop < 2_000)
    }
}

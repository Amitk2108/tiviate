package app.tiviate

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reports 585 and 808: a file that gives its picture an odd height (720×405), which no decoder of the box started with. */
@RunWith(AndroidJUnit4::class)
class OddSizeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val film get() = File(app.cacheDir, "odd.mp4")

    @After
    fun tearDown() {
        instrumentation.runOnMainSync { app.graph.player.stopVod() }
        film.delete()
    }

    @Test
    fun aFilmWithAnOddHeightPlays() {
        instrumentation.context.assets.open("fixture/odd/odd.mp4").use { from -> film.outputStream().use { from.copyTo(it) } }
        instrumentation.runOnMainSync { app.graph.player.playVod("file://${film.path}", "test:odd", 0, null) }
        val engine = app.graph.player.engine
        val deadline = System.currentTimeMillis() + 15_000
        var position = 0L
        var height = 0
        while (System.currentTimeMillis() < deadline && position < 2_000) {
            Thread.sleep(250)
            instrumentation.runOnMainSync { position = engine.player.currentPosition; height = engine.player.videoFormat?.height ?: 0 }
        }
        assertTrue("the clip says an odd height ($height)", height % 2 == 1)
        assertTrue("plays ($position ms; ${engine.state.value.error})", position >= 2_000)
    }
}

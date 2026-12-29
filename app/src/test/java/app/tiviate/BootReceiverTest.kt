package app.tiviate

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class BootReceiverTest {

    private val app = ApplicationProvider.getApplicationContext<TiviateApp>()

    @Test
    fun opensTiviateOnBootOnlyWhenTurnedOn() {
        // The setting is read off the main thread now (goAsync): the answer comes a moment later.
        fun started(waitMs: Long): Intent? {
            val until = System.currentTimeMillis() + waitMs
            while (System.currentTimeMillis() < until) shadowOf(app).nextStartedActivity?.let { return it } ?: Thread.sleep(50)
            return null
        }
        runBlocking { app.graph.settings.update { it.copy(autoStartOnBoot = false) } }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull("off: stays closed", started(1_000))

        runBlocking { app.graph.settings.update { it.copy(autoStartOnBoot = true) } }
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(MainActivity::class.java.name, started(5_000)?.component?.className)
    }
}

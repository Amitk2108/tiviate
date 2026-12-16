package app.tiviate.player

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.sync.HttpClients
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.LooperMode

@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class UpmixSettingsTest {
    @Test
    fun upmixIsOptInAndRebuildsThePlayerOnToggleOnly() {
        val settings = AppSettings(tunneling = true)
        assertFalse(settings.stereoUpmix)
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), settings)
        try {
            val original = engine.player
            val enabled = settings.copy(stereoUpmix = true)
            engine.reconfigure(enabled)
            val upmixed = engine.player
            assertNotSame(original, upmixed)
            engine.reconfigure(enabled)
            assertSame(upmixed, engine.player)
            engine.reconfigure(settings)
            assertNotSame(upmixed, engine.player)
        } finally {
            engine.release()
        }
    }
}

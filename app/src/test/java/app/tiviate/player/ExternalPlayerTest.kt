package app.tiviate.player

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Sofiane: with "Always open channels in another player", the picker shows once, not at every channel switch. */
@RunWith(AndroidJUnit4::class)
class ExternalPlayerTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val url = "http://example.com/live/1.ts"

    @Before
    fun clean() = ExternalPlayer.forget(app)

    private fun picked(packageName: String) = PlayerChosenReceiver().onReceive(
        app, Intent().putExtra(Intent.EXTRA_CHOSEN_COMPONENT, ComponentName(packageName, "$packageName.Player")),
    )

    @Test
    fun picksOnceThenSwitchesStraightToThatPlayer() {
        ExternalPlayer.open(app, url, "One", useRemembered = true)
        assertEquals("nothing remembered: the picker", Intent.ACTION_CHOOSER, shadowOf(app).nextStartedActivity.action)

        picked("org.videolan.vlc")
        ExternalPlayer.open(app, url, "Two", useRemembered = true)
        val direct = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, direct.action)
        assertEquals("org.videolan.vlc", direct.`package`)
        assertEquals(url, direct.dataString)

        ExternalPlayer.open(app, url, "Three")
        assertEquals("the Other player option still asks, to change the player", Intent.ACTION_CHOOSER, shadowOf(app).nextStartedActivity.action)
    }

    @Test
    fun neverRemembersTiviateItself() {
        picked(app.packageName)
        assertNull(ExternalPlayer.remembered(app))
    }

    @Test
    fun anUninstalledPlayerIsForgotten() {
        picked("gone.player")
        shadowOf(app).checkActivities(true)
        ExternalPlayer.open(app, url, "One", useRemembered = true)
        assertNull(ExternalPlayer.remembered(app))
    }
}

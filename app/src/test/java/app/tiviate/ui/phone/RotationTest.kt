package app.tiviate.ui.phone

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/** Discussion #69 (AlexYangYH): turn with the device on phones and tablets, even with auto-rotate off. */
@RunWith(AndroidJUnit4::class)
class RotationTest {

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @After
    fun tearDown() = Rotation.setFollowTilt(activity, false)

    @Test
    fun followingTheTiltUsesTheSensorAndOffObeysTheRotationLock() {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        Rotation.setFollowTilt(activity, true)
        assertEquals("the sensor, whatever the rotation lock", ActivityInfo.SCREEN_ORIENTATION_SENSOR, activity.requestedOrientation)
        Rotation.setFollowTilt(activity, false)
        assertEquals("the phone's own rotation setting again", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
    }

    @Test
    fun aScreenHoldingLandscapeKeepsItAndGetsTheSensorWhenItLetsGo() {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE // a film or multi-view
        Rotation.setFollowTilt(activity, true)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
        Rotation.free(activity) // the film closes
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR, activity.requestedOrientation)
    }
}

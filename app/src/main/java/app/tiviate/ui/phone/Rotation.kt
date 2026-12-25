package app.tiviate.ui.phone

import android.app.Activity
import android.content.pm.ActivityInfo
import android.provider.Settings
import android.view.OrientationEventListener

/**
 * Fullscreen on a phone means landscape. The fullscreen button turns the screen and holds it there
 * until the phone is actually turned that way; then the sensor takes over again, as in video apps.
 */
object Rotation {
    private var listener: OrientationEventListener? = null

    /** The screen was turned sideways by Tiviate's own button (not by turning the device): Back turns it back. */
    @Volatile var buttonFullscreen = false
        private set

    /** "Turn with the device, even with auto-rotate off" (Settings, discussion #69): the sensor decides, not the rotation lock. */
    @Volatile var followTilt = false
        private set

    /** The screen turns as it may: with the device (followTilt), else as the phone's own rotation setting says. */
    fun free(activity: Activity) {
        activity.requestedOrientation = if (followTilt) ActivityInfo.SCREEN_ORIENTATION_SENSOR else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    /** The setting changed: applied at once unless a screen holds an orientation (a film, multi-view, the fullscreen button). */
    fun setFollowTilt(activity: Activity, on: Boolean) {
        followTilt = on
        val o = activity.requestedOrientation
        if (o == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED || o == ActivityInfo.SCREEN_ORIENTATION_SENSOR) free(activity)
    }

    /** "Fullscreen stays upright" (Settings; Reddit, kaczi99): the fullscreen button fills the upright screen instead of turning it. */
    @Volatile var keepUpright = false

    /** The full player shown on the upright screen by the fullscreen button ([keepUpright]). */
    val uprightFullscreen = androidx.compose.runtime.mutableStateOf(false)

    fun fullscreen(activity: Activity, on: Boolean) {
        val portrait = activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        if (on && keepUpright && portrait) { uprightFullscreen.value = true; return }
        if (!on && uprightFullscreen.value) {
            uprightFullscreen.value = false
            if (portrait) return // turned sideways meanwhile: turned back upright as usual
        }
        release()
        buttonFullscreen = on
        activity.requestedOrientation =
            if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        // With auto-rotate off the viewer turns the screen only with this button, so keep the choice (unless Tiviate follows the tilt).
        val autoRotate = followTilt || Settings.System.getInt(activity.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        if (!autoRotate) return
        listener = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                val sideways = degrees in 60..120 || degrees in 240..300
                val upright = degrees <= 30 || degrees >= 330 || degrees in 150..210
                if ((on && sideways) || (!on && upright)) {
                    free(activity)
                    release()
                    buttonFullscreen = false // the device itself is sideways now
                }
            }
        }.also { if (it.canDetectOrientation()) it.enable() }
    }

    fun release() {
        listener?.disable()
        listener = null
    }

    /**
     * GitHub #155: a car's screen never turns upright, so "leave fullscreen" (turn upright) did nothing and Back led
     * nowhere. Until a device has been seen upright, its fullscreen works as on a TV: Back opens the TV guide.
     */
    fun canTurnUpright(context: android.content.Context): Boolean =
        seenUpright || prefs(context).getBoolean(SEEN_UPRIGHT, false).also { seenUpright = it }

    fun markUpright(context: android.content.Context) {
        if (seenUpright) return
        seenUpright = true
        prefs(context).edit().putBoolean(SEEN_UPRIGHT, true).apply()
    }

    @Volatile private var seenUpright = false
    private const val SEEN_UPRIGHT = "seen_upright"
    private fun prefs(context: android.content.Context) = context.getSharedPreferences("rotation", android.content.Context.MODE_PRIVATE)
}

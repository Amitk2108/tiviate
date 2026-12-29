package app.tiviate

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * "Start Tiviate when the TV turns on". Works on Fire TV and Android TV up to Android 9; newer
 * Android versions may block apps from opening themselves at boot.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? TiviateApp ?: return
        // Google Play builds don't start with the TV (it needs "Display over other apps"; a Tiviate backup may have it on).
        if (BuildConfig.PLAY) return
        // Read off the main thread: while the device boots, the settings file can take many seconds (ANR on the phone image, 29 Dec).
        val pending = goAsync()
        app.graph.appScope.launch(Dispatchers.IO) {
            try {
                if (app.graph.settings.settings.first().autoStartOnBoot)
                    context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } finally {
                pending.finish()
            }
        }
    }
}

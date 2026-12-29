package app.tiviate

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes

/**
 * The launcher icons to choose from (Settings → Appearance → App icon). Each is an activity-alias in the manifest
 * and exactly one is enabled. The first keeps the launcher name older versions had, so home-screen shortcuts survive.
 *
 * Android closes the app when the alias that started it is switched off, so a choice waits until Tiviate
 * leaves the screen ([applyPending] from the activity's onStop).
 */
object AppIcons {
    data class Choice(val key: String, val alias: String, val label: String, @DrawableRes val preview: Int)

    val all = listOfNotNull(
        Choice("classic", "app.tiviate.MainActivity", "TVphile", R.drawable.icon_preview_tvphile),
        // The old name's icon: not in the Google Play build (another app's name close to it, Play's trademark rules).
        Choice("tiviate", "app.tiviate.icon.Tiviate", "Tiviate", R.drawable.icon_preview_classic).takeIf { !BuildConfig.PLAY },
        Choice("tv", "app.tiviate.icon.Tv", "TV", R.drawable.icon_preview_tv),
        Choice("retro", "app.tiviate.icon.Retro", "Retro TV", R.drawable.icon_preview_retro),
        Choice("play", "app.tiviate.icon.Play", "Play", R.drawable.icon_preview_play),
        Choice("satellite", "app.tiviate.icon.Satellite", "Satellite", R.drawable.icon_preview_satellite),
        Choice("mono", "app.tiviate.icon.Mono", "Mono", R.drawable.icon_preview_mono),
        Choice("blue", "app.tiviate.icon.Blue", "Blue", R.drawable.icon_preview_blue),
        Choice("dark", "app.tiviate.icon.Dark", "Dark", R.drawable.icon_preview_dark),
    )

    private fun prefs(context: Context) = context.getSharedPreferences("app_icon", Context.MODE_PRIVATE)
    private fun component(context: Context, c: Choice) = ComponentName(context.packageName, c.alias)

    /** The icon the launcher shows now. */
    fun current(context: Context): Choice {
        val pm = context.packageManager
        return all.firstOrNull { c ->
            when (pm.getComponentEnabledSetting(component(context, c))) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> c == all.first() // as the manifest says
                else -> false
            }
        } ?: all.first()
    }

    /** The icon picked but not shown yet (it changes when Tiviate leaves the screen), or null. */
    fun pending(context: Context): Choice? = prefs(context).getString("pending", null)?.let { k -> all.firstOrNull { it.key == k } }

    fun choose(context: Context, choice: Choice) {
        prefs(context).edit().apply { if (choice == current(context)) remove("pending") else putString("pending", choice.key) }.apply()
    }

    /** Shows the pending icon in the launcher: the new one is switched on first, so there is always one. */
    fun applyPending(context: Context) {
        val choice = pending(context) ?: return
        prefs(context).edit().remove("pending").apply()
        val pm = context.packageManager
        pm.setComponentEnabledSetting(component(context, choice), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        for (other in all) if (other != choice) {
            pm.setComponentEnabledSetting(component(context, other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }
    }
}

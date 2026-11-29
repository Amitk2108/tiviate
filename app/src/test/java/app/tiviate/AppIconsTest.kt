package app.tiviate

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Reddit wish: a choice of app icons. Each is a launcher activity-alias; exactly one is enabled. */
@RunWith(AndroidJUnit4::class)
class AppIconsTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun launcherEntries() = context.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setPackage(context.packageName), 0,
    ).map { it.activityInfo.name }

    @Test
    fun aChosenIconWaitsUntilTheAppLeavesTheScreen() {
        assertEquals("classic", AppIcons.current(context).key)
        val tv = AppIcons.all.first { it.key == "tv" }
        AppIcons.choose(context, tv)
        assertEquals(tv, AppIcons.pending(context))
        assertEquals("not switched while Tiviate is on the screen", listOf("app.tiviate.MainActivity"), launcherEntries())

        AppIcons.applyPending(context)
        assertEquals(tv, AppIcons.current(context))
        assertNull(AppIcons.pending(context))
        assertEquals(listOf("app.tiviate.icon.Tv"), launcherEntries())
    }

    @Test
    fun choosingTheIconShownCancelsAPendingChange() {
        AppIcons.choose(context, AppIcons.all.last())
        AppIcons.choose(context, AppIcons.all.first())
        assertNull(AppIcons.pending(context))
        AppIcons.applyPending(context)
        assertEquals(listOf("app.tiviate.MainActivity"), launcherEntries())
    }
}

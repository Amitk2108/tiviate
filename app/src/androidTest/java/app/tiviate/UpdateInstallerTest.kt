package app.tiviate

import android.content.Intent
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.update.UpdateChecker
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Discussion #148 (Haier TV, Android 14): an update opened a file manager; the system installer is now asked by name. */
@RunWith(AndroidJUnit4::class)
class UpdateInstallerTest {

    @Test
    fun anUpdateGoesToTheSystemInstaller() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val apk = File(context.cacheDir, "updates/Tiviate-test.apk").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(0)) }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
            val installer = UpdateChecker.systemInstaller(context, Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive"))
            assertNotNull("the system installer is found", installer)
            assertTrue(installer!!.packageName, "packageinstaller" in installer.packageName)
        } finally {
            apk.delete()
        }
    }
}

package app.tiviate.data.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/** Reddit (Cool_Preference4053, 7 Dec 2026): "Couldn't save the backup: Unknown URL content://media/external/downloads". */
@RunWith(AndroidJUnit4::class)
class BackupFilesTest {

    /** A TV whose media store has no Downloads collection: it refuses every request for it, as on that viewer's TV. */
    class NoDownloads : ContentProvider() {
        override fun onCreate() = true
        override fun insert(uri: Uri, values: ContentValues?): Uri? = throw IllegalArgumentException("Unknown URL $uri")
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? =
            throw IllegalArgumentException("Unknown URL $uri")
        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aTvThatRefusesTheDownloadFolderKeepsTheBackupInTiviatesOwnFolder() {
        Robolectric.setupContentProvider(NoDownloads::class.java, MediaStore.AUTHORITY)
        runBlocking {
            val where = BackupFiles.save(context, """{"version":1}""")
            assertTrue("says where it went: $where", where.startsWith("Android/data/${context.packageName}/"))
            val found = BackupFiles.list(context)
            assertEquals("offered for Restore", 1, found.size)
            assertEquals("""{"version":1}""", BackupFiles.read(context, found.single().uri))
        }
    }
}

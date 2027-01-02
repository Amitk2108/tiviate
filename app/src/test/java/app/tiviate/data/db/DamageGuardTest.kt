package app.tiviate.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SettingsStore
import app.tiviate.data.backup.Backup
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Reports 337 and 483: SQLite reported damage, the database was deleted with every playlist, and Tiviate closed. */
@RunWith(AndroidJUnit4::class)
class DamageGuardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: TiviateDatabase

    @Before
    fun setUp() {
        context.deleteDatabase(NAME)
        db = TiviateDatabase.create(context)
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        context.deleteDatabase(NAME)
        File(context.filesDir, DamageGuard.RESCUE).delete()
    }

    private suspend fun seed(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "Home", type = PlaylistType.M3U_URL, url = "http://h/p.m3u"))
        db.channels().insertAll(
            (1..20).map {
                ChannelEntity(
                    playlistId = pid, stableKey = "k$it", number = it, name = "Sport $it", groupName = "A", logoUrl = null,
                    streamUrl = "http://h/$it", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
                    logoFallback = null, catchupDays = null, sortIndex = it, syncStamp = 1,
                )
            },
        )
        return pid
    }

    @Test
    fun aDamagedSearchIndexLeavesThePlaylistsAlone() = runBlocking {
        val pid = seed()
        assertEquals(20, db.channels().search(pid, "sport*").size)
        db.openHelper.writableDatabase.execSQL("UPDATE channel_fts_segdir SET root = x'FFFFFFFFFFFFFFFFFFFF'")

        val failure = runCatching { db.channels().search(pid, "sport*") }.exceptionOrNull()
        assertTrue("the search reports the damage: $failure", failure is SQLiteDatabaseCorruptException)

        assertEquals("the database is still there", listOf("Home"), db.playlists().all().map { it.name })
        // The index is built again behind the scenes, once the failed search has let go of the database.
        var found = 0
        for (i in 1..100) {
            found = runCatching { db.channels().search(pid, "sport*").size }.getOrDefault(0)
            if (found == 20) break
            Thread.sleep(50)
        }
        assertEquals("the search works again", 20, found)
    }

    /** Report 864: it closed Tiviate at every start. */
    @Test
    fun aDamagedSettingsFileStartsAgainWithTheDefaults() = runBlocking {
        val file = File(context.cacheDir, "damaged-settings.preferences_pb")
        file.writeBytes(ByteArray(64) { 0x55 })
        val store = SettingsStore.forFile(file)
        assertEquals(20, store.settings.first().stuckRestartSec)
        store.update { it.copy(stuckRestartSec = 10) }
        assertEquals("and saves again", 10, store.settings.first().stuckRestartSec)
        file.delete()
        Unit
    }

    @Test
    fun aDamagedDatabaseComesBackWithItsPlaylists() = runBlocking {
        val pid = seed()
        val sql = db.openHelper.writableDatabase
        val root = sql.query("SELECT rootpage FROM sqlite_master WHERE name = 'channel'").use { it.moveToFirst(); it.getLong(0) }
        val pageSize = sql.query("PRAGMA page_size").use { it.moveToFirst(); it.getLong(0) }
        // Everything into the file itself (it sits in the write-ahead log until then), and the file closed.
        sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        db.close()
        // The channel table's first page is overwritten: a file damaged on disk.
        RandomAccessFile(context.getDatabasePath(NAME), "rw").use { f -> f.seek((root - 1) * pageSize); f.write(ByteArray(64) { 0x55 }) }
        db = TiviateDatabase.create(context)

        var restarts = 0
        DamageGuard.restart = { restarts++ }
        val failure = runCatching { db.channels().allInPlaylist(pid) }.exceptionOrNull()
        DamageGuard.restart = null
        assertTrue("Tiviate starts again at once (reports 788 and 863)", restarts > 0)
        assertTrue("reading the channels reports the damage: $failure", failure is SQLiteDatabaseCorruptException)
        val rescued = File(context.filesDir, DamageGuard.RESCUE)
        assertTrue("the playlists were saved before the database went", rescued.exists())

        // The next start: Android has deleted the damaged file, so the database is new and empty. One in memory stands in
        // for it: Windows, where these tests also run, doesn't delete a file that was open.
        val fresh = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
        try {
            val reloaded = ArrayList<Long>()
            val settings = SettingsStore.forFile(File(context.filesDir, "damage-test-${System.nanoTime()}.preferences_pb"))
            DamageGuard.restoreRescued(context, Backup(fresh, settings, "1.6.1")) { reloaded += it }
            assertEquals(listOf("Home"), fresh.playlists().all().map { it.name })
            assertEquals("its channels are fetched again", listOf(pid), reloaded)
            assertFalse(rescued.exists())
        } finally {
            fresh.close()
        }
    }

    private companion object {
        const val NAME = "tiviate.db"
    }
}

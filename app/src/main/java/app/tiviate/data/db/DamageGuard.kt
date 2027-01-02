package app.tiviate.data.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import app.tiviate.data.EventLog
import app.tiviate.data.backup.Backup
import java.io.File
import org.json.JSONObject

/**
 * What happens when SQLite reports the database damaged. Room's own answer closes it and deletes the file: every playlist
 * gone, then Tiviate closing on "connection is closed" (reports 337 and 483). Here the database is checked first. One
 * that is whole stays, and the search index (where damage that leaves the rest whole sits) is built again. One that
 * isn't has its small tables written out before it goes, and [restoreRescued] brings them back at the next start, which
 * comes at once while Tiviate is on the screen ([restart]).
 */
internal class DamageGuard(private val context: Context) : SupportSQLiteOpenHelper.Factory {
    private val prefs get() = context.getSharedPreferences("db_damage", Context.MODE_PRIVATE)
    private var kept = 0

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val room = configuration.callback
        val guarded = object : SupportSQLiteOpenHelper.Callback(room.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)
            override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = room.onUpgrade(db, oldVersion, newVersion)
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = room.onDowngrade(db, oldVersion, newVersion)
            override fun onOpen(db: SupportSQLiteDatabase) {
                room.onOpen(db)
                // A rebuild the last run didn't get to.
                if (prefs.getBoolean(REBUILD, false)) runCatching { rebuildIndex(db) }
            }
            override fun onCorruption(db: SupportSQLiteDatabase) {
                if (keep(db)) return
                rescue(db)
                room.onCorruption(db)
                // What was being read would end on "connection is closed" and close Tiviate (reports 788 and 863).
                restart?.invoke()
            }
        }
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context).name(configuration.name).callback(guarded)
                .noBackupDirectory(configuration.useNoBackupDirectory).allowDataLossOnRecovery(configuration.allowDataLossOnRecovery).build(),
        )
    }

    /** True for a database that is whole: it stays, and the search index is built again once the failed statement has let go of it. */
    private fun keep(db: SupportSQLiteDatabase): Boolean = runCatching {
        // shortcut: the third report in one run gives up on keeping it; the count isn't kept across starts.
        if (!db.isOpen || ++kept > 2) return false
        // SQLite 3.44 and later check the search index here too: its faults don't count against the database.
        val faults = db.query("PRAGMA quick_check(20)").use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        if (faults.isEmpty() || faults.any { !it.equals("ok", ignoreCase = true) && "channel_fts" !in it }) return false
        EventLog.problem("Database", "SQLite reported damage in a database that checks out whole: building the search index again")
        prefs.edit().putBoolean(REBUILD, true).apply()
        kotlin.concurrent.thread(name = "search-index") { runCatching { rebuildIndex(db) } }
        true
    }.getOrDefault(false)

    private fun rebuildIndex(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT INTO channel_fts(channel_fts) VALUES('rebuild')")
        prefs.edit().putBoolean(REBUILD, false).apply()
    }

    /** The playlists and what the viewer set up on them, written out before the database goes. */
    private fun rescue(db: SupportSQLiteDatabase) {
        val file = File(context.filesDir, RESCUE)
        runCatching {
            if (!db.isOpen) return@runCatching
            val tables = JSONObject()
            // Each table by itself: a damaged one is left out and the rest still come back.
            for (table in Backup.TABLES) runCatching { tables.put(table, Backup.rows(db.query("SELECT * FROM `$table`"))) }
            runCatching { tables.put("epg_source", Backup.rows(db.query("SELECT * FROM epg_source WHERE origin = 'MANUAL'"))) }
            if ((tables.optJSONArray("playlist")?.length() ?: 0) == 0) return@runCatching
            file.writeText(JSONObject().put("app", app.tiviate.APP_NAME).put("format", Backup.FORMAT).put("tables", tables).toString())
        }
        EventLog.problem("Database", "SQLite reported damage: the database starts again" + if (file.exists()) ", its playlists come back at the next start" else "")
    }

    companion object {
        const val RESCUE = "rescued-setup.json"
        /** Starts Tiviate again; set while it is on the screen. */
        @Volatile var restart: (() -> Unit)? = null
        private const val REBUILD = "rebuild_search_index"

        /** At start: a setup saved from a damaged database goes into the new one, and its playlists load again. */
        suspend fun restoreRescued(context: Context, backup: Backup, reloadPlaylist: suspend (Long) -> Unit) {
            val file = File(context.filesDir, RESCUE)
            if (!file.exists()) return
            // Gone whether or not it could be read: a restore that fails isn't tried again at every start.
            try { backup.restore(file.readText(), reloadPlaylist = reloadPlaylist) } finally { file.delete() }
            EventLog.note("Database", "the playlists saved from the damaged database are back")
        }
    }
}

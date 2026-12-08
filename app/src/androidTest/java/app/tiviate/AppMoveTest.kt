package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import app.tiviate.data.backup.AppMove
import app.tiviate.data.backup.Backup
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Moving to the renamed app on Google Play (owner, 8 Dec 2026): "Move everything" hands the whole backup to the new
 * app, which asks to restore it. Here Tiviate stands in for its successor: it sends the backup to itself.
 */
@RunWith(AndroidJUnit4::class)
class AppMoveTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private val app get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val graph get() = app.graph

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).forEach { it.finish() }
        }
        fixtures.shutdown()
    }

    private fun progressRows() = graph.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM watch_progress").use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun theWholeBackupArrivesInTheNewAppsRestoreQuestion() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id) }
            graph.db.openHelper.writableDatabase.execSQL(
                "INSERT INTO watch_progress (playlistId, itemKey, title, poster, positionMs, durationMs, updatedAt, finished) VALUES ($id, 'movie:1', 'Film', NULL, 60000, 600000, 1, 0)",
            )
        }
        // Tiviate isn't open: the move starts the new app itself, which asks to restore.
        val json = runBlocking { Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME).toJson() }

        var sent = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync { sent = AppMove.send(app, json, app.packageName) }
        assertTrue(sent)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("restore_backup_dialog") }

        graph.db.openHelper.writableDatabase.execSQL("DELETE FROM watch_progress")
        rule.onNodeWithTag("restore_backup_confirm").activate()
        rule.waitUntil(20_000) { !rule.onAllNodesWithTagExists("restore_backup_dialog") }
        rule.waitUntil(10_000) { progressRows() == 1 }
    }
}

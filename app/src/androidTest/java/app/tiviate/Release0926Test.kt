package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SyncProgress
import app.tiviate.data.backup.CloudStore
import app.tiviate.data.backup.SyncCode
import app.tiviate.data.backup.needsLogin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.26 on the TV: sync with a code (owner, 24 Dec), restoring from one on the first screen, and its Settings. */
@RunWith(AndroidJUnit4::class)
class Release0926Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val relay = CloudStore.server

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        CloudStore.server = fixtures.url("/").trimEnd('/') // never the real relay from a test
    }

    @After
    fun tearDown() {
        CloudStore.server = relay
        scenario?.close()
        fixtures.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(800)
    }

    private fun settingsNow() = runBlocking { graph.settings.settings.first() }

    /** Another TV's setup under a new sync code (an Xtream playlist with its login, and a favourite); then this TV is empty again. */
    private fun codeFromAnotherTv(logins: Boolean): String = runBlocking {
        val id = graph.playlists.addXtream("Living room", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        val sql = graph.db.openHelper.writableDatabase
        val key = sql.query("SELECT stableKey FROM channel WHERE playlistId = $id LIMIT 1").use { it.moveToFirst(); it.getString(0) }
        sql.execSQL("INSERT INTO favorite (playlistId, stableKey, addedAt, position) VALUES ($id, ?, 1, 0)", arrayOf(key))
        graph.settings.update { it.copy(cloudSyncLogins = logins, activePlaylistId = id) }
        val code = SyncCode.new()
        graph.deviceSync.cloudStore(code, "other-tv").create(graph.deviceSync.side.snapshot())
        graph.db.clearAllTables()
        graph.settings.update { it.copy(cloudSyncLogins = false, syncMode = "off", syncCloudCode = null, syncBases = null) }
        code
    }

    private fun favourites() = runBlocking { graph.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM favorite").use { it.moveToFirst(); it.getInt(0) } }

    /** A new TV: "Restore with a sync code" on the first screen, the code sent from a phone. Logins stay behind by default. */
    @Test
    fun aNewTvGetsEverythingButTheLoginsFromASyncCode() {
        val code = codeFromAnotherTv(logins = false)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_sync_code") }
        rule.onNodeWithTag("welcome_sync_code").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_code") }
        shot("sync_code_dialog")
        // Typed on a phone, lower case and with dashes: still the code.
        assertEquals(200, rule.sendFromPhone("sync_code" to SyncCode.pretty(code).lowercase()))
        rule.waitUntil(30_000) { rule.onAllNodesWithTagExists("sync_cloud_login_0") }
        shot("sync_code_logins_missing")
        val playlist = runBlocking { graph.db.playlists().all() }.single()
        assertEquals("Living room", playlist.name)
        assertTrue("the login stayed on the other TV", playlist.needsLogin)
        assertEquals(1, favourites())
        assertEquals("cloud" to code, settingsNow().let { it.syncMode to it.syncCloudCode })
        // Entering the login: the playlist's own edit screen.
        rule.onNodeWithTag("sync_cloud_login_0").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("field_user_input") || rule.onAllNodesWithTagExists("field_username_input") || rule.textExists("Username") }
        shot("sync_code_edit_login")
    }

    /** With "Sync playlist logins" on at the other TV, the playlist comes ready to play. */
    @Test
    fun withLoginsOnThePlaylistComesReady() {
        val code = codeFromAnotherTv(logins = true)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_sync_code") }
        rule.onNodeWithTag("welcome_sync_code").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_code") }
        assertEquals(200, rule.sendFromPhone("sync_code" to code))
        rule.waitUntil(30_000) { runBlocking { graph.db.playlists().all() }.let { it.size == 1 && !it[0].needsLogin } }
        rule.waitUntil(15_000) { !rule.onAllNodesWithTagExists("welcome_screen") }
        assertEquals(1, favourites())
        assertTrue(settingsNow().cloudSyncLogins)
        shot("sync_code_restored")
    }

    /** A wrong code is said so, and isn't kept. */
    @Test
    fun aCodeNobodyMadeIsRefused() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_sync_code") }
        rule.onNodeWithTag("welcome_sync_code").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_code") }
        assertEquals(200, rule.sendFromPhone("sync_code" to SyncCode.new()))
        rule.waitUntil(15_000) { rule.textExists("no setup has this sync code") }
        assertEquals("off", settingsNow().syncMode)
        assertEquals(null, settingsNow().syncCloudCode)
    }

    /** GitHub #200 (trmdi): "Show Ask Tiviate" off takes its card out of the options and its entry out of the side menu. */
    @Test
    fun askTiviateCanBeHiddenEverywhere() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, assistantShown = false) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("options_panel") }
        assertTrue(rule.onAllNodesWithTagExists("option_channels"))
        assertFalse(rule.onAllNodesWithTagExists("option_assistant"))
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("options_panel") }
        // The TV guide's side menu: Right to the guide, Left to its groups, Left again.
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        assertTrue(rule.onAllNodesWithTagExists("rail_settings"))
        assertFalse(rule.onAllNodesWithTagExists("rail_assistant"))
        // On again: both come back.
        runBlocking { graph.settings.update { it.copy(assistantShown = true) } }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("rail_assistant") }
    }

    /** Settings → Sync → Sync code: start one, see this device, show the code, change it (the old one stops), delete it. */
    @Test
    fun settingsStartsShowsChangesAndDeletesACode() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, syncMode = "cloud") }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        rule.openCategories()
        rule.downUntilFocused("Settings")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag("section_sync").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sync_cloud_start") }
        shot("sync_code_start")
        rule.onNodeWithTag("sync_cloud_start").activate()
        rule.waitUntil(15_000) { settingsNow().syncCloudCode != null && rule.onAllNodesWithTagExists("sync_cloud_device_0") }
        val first = settingsNow().syncCloudCode!!
        assertEquals(1, fixtures.relay.size)
        rule.waitUntil(5_000) { rule.textExists(SyncCode.pretty(first)) }
        shot("sync_code_settings")

        rule.onNodeWithTag("sync_cloud_change").performScrollTo().activate()
        rule.onNodeWithTag("sync_cloud_confirm").performScrollTo().activate()
        rule.waitUntil(15_000) { settingsNow().syncCloudCode != first }
        assertNotEquals(first, settingsNow().syncCloudCode)
        assertEquals("the old code opens nothing now", 1, synchronized(fixtures.relay) { fixtures.relay.values.count { it.second == null } })
        rule.waitUntil(5_000) { rule.textExists(SyncCode.pretty(settingsNow().syncCloudCode!!)) }
        rule.waitUntil(15_000) { rule.textExists("New code made") } // the step is over (its last sync done)
        shot("sync_code_changed")

        rule.onNodeWithTag("sync_cloud_delete").performScrollTo().activate()
        rule.onNodeWithTag("sync_cloud_confirm").performScrollTo().activate()
        rule.waitUntil(15_000) { settingsNow().syncMode == "off" }
        assertFalse(synchronized(fixtures.relay) { fixtures.relay.values.any { it.second != null } })
    }
}

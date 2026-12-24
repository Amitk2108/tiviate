package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.BufferPreset
import app.tiviate.data.SyncProgress
import app.tiviate.data.backup.SyncCode
import app.tiviate.data.backup.SyncDirection
import app.tiviate.data.backup.needsLogin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A sync code between two real devices on the LIVE relay (sync-relay, Cloudflare), step by step; never in a normal run
 * (-e live true). Both run the fixture on one port, so the TV's playlist link plays on the phone too.
 *  1. TV: -e live true -e class app.tiviate.LiveSyncCheck#tvSeed       → logs "LIVESYNC code=…"
 *  2. phone: -e live true -e phone true -e code … -e class app.tiviate.LiveSyncCheck#phoneJoin
 *  3. TV: -e live true -e class app.tiviate.LiveSyncCheck#tvCheck
 *  4. TV: -e live true -e class app.tiviate.LiveSyncCheck#tvDelete
 *  5. phone: -e live true -e class app.tiviate.LiveSyncCheck#phoneAfterDelete
 * pm clear only before step 1 (TV) and step 2 (phone).
 */
@RunWith(AndroidJUnit4::class)
class LiveSyncCheck {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val args get() = InstrumentationRegistry.getArguments()

    @Before
    fun setUp() {
        assumeTrue(args.getString("live") == "true")
        fixtures = FixtureServer().start(PORT)
    }

    @After
    fun tearDown() {
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    private fun log(text: String) = android.util.Log.i("LIVESYNC", text)

    private fun shot(name: String) {
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(800)
    }

    private fun settings() = runBlocking { graph.settings.settings.first() }
    private fun query(sql: String): List<List<String?>> = runBlocking {
        graph.db.openHelper.readableDatabase.query(sql).use { c -> buildList { while (c.moveToNext()) add((0 until c.columnCount).map { c.getString(it) }) } }
    }
    private fun fixturePlaylist() = query("SELECT id FROM playlist WHERE name = 'Fixture'").single()[0]!!.toLong()
    private fun channel(sortIndex: Int) = query("SELECT stableKey, name, number, hidden, renamed FROM channel WHERE playlistId = ${fixturePlaylist()} ORDER BY sortIndex LIMIT 1 OFFSET $sortIndex").single()
    private fun favourites() = query("SELECT COUNT(*) FROM favorite")[0][0]!!.toInt()

    /** Step 1, the TV: two playlists, favourites, a renamed, a renumbered and a hidden channel, settings; a new sync code. */
    @Test
    fun tvSeed() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val xt = graph.playlists.addXtream("Living room", XtreamCredentials(fixtures.url("/").trimEnd('/'), "tvuser", "tvpass"), preferHls = true)
            graph.playlists.sync(xt).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val sql = graph.db.openHelper.writableDatabase
            val keys = (0..3).map { channel(it)[0]!! }
            sql.execSQL("INSERT INTO favorite (playlistId, stableKey, addedAt, position) VALUES ($id, ?, 1, 0), ($id, ?, 2, 1)", arrayOf(keys[0], keys[1]))
            sql.execSQL("UPDATE channel SET originalName = name, name = 'Renamed by TV', renamed = 1 WHERE playlistId = $id AND stableKey = ?", arrayOf(keys[1]))
            sql.execSQL("UPDATE channel SET ownNumber = 77, number = 77 WHERE playlistId = $id AND stableKey = ?", arrayOf(keys[2]))
            sql.execSQL("UPDATE channel SET hidden = 1 WHERE playlistId = $id AND stableKey = ?", arrayOf(keys[3]))
            graph.settings.update { it.copy(activePlaylistId = id, showClock = false, bannerTimeoutMs = 9_000, bufferPreset = BufferPreset.LARGE) }
            val code = graph.deviceSync.startCloud()
            log("code=$code devices=${graph.deviceSync.cloudDevices.value.map { it.name }}")
        }
        assertEquals("cloud", settings().syncMode)
    }

    /** Step 2, the phone: "Restore with a sync code" on the first screen, typed; everything but the logins comes. */
    @Test
    fun phoneJoin() {
        val code = SyncCode.parse(args.getString("code").orEmpty())!!
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_sync_code") }
        runCatching { rule.onNodeWithTag("welcome_sync_code").performScrollTo() }
        rule.onNodeWithTag("welcome_sync_code").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sync_cloud_join_code_input") }
        rule.onNodeWithTag("sync_cloud_join_code_input").performTextInput(SyncCode.pretty(code))
        rule.onNodeWithTag("sync_cloud_join").performClick()
        rule.waitUntil(60_000) { rule.onAllNodesWithTagExists("sync_cloud_login_0") }
        shot("live_phone_logins")
        val playlists = runBlocking { graph.db.playlists().all() }
        log("phone playlists=${playlists.map { it.name + (if (it.needsLogin) " (needs login)" else "") }}")
        assertEquals(setOf("Fixture", "Living room"), playlists.map { it.name }.toSet())
        assertTrue("the Xtream login stayed on the TV", playlists.single { it.name == "Living room" }.needsLogin)
        assertTrue("the M3U link (it carries the account) too", playlists.single { it.name == "Fixture" }.needsLogin)
        assertFalse(playlists.single { it.name == "Living room" }.xtreamPass == "tvpass")
        assertEquals("favourites", 2, favourites())
        // The viewer enters the M3U link on the phone: the channels load, and the TV's channel choices come with the next sync.
        runBlocking {
            val id = fixturePlaylist()
            graph.db.openHelper.writableDatabase.execSQL("UPDATE playlist SET url = ? WHERE id = $id", arrayOf(fixtures.url("/list.m3u")))
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            log("phone after the link: ${graph.deviceSync.syncNow()}")
        }
        assertEquals("renamed", "Renamed by TV", channel(1)[1])
        assertEquals("renumbered", "77", channel(2)[2])
        assertEquals("hidden", "1", channel(3)[3])
        val s = settings()
        assertEquals("synced settings", false to 9_000, s.showClock to s.bannerTimeoutMs)
        assertEquals("this device's own buffer isn't synced", BufferPreset.MEDIUM, s.bufferPreset)
        assertEquals(code, s.syncCloudCode)
        log("phone devices=${graph.deviceSync.cloudDevices.value.map { it.name + " seen " + it.seenAt }}")
        assertEquals(2, graph.deviceSync.cloudDevices.value.size)
        // A change on the phone: another favourite and a setting.
        runBlocking {
            val id = fixturePlaylist()
            graph.db.openHelper.writableDatabase.execSQL("INSERT INTO favorite (playlistId, stableKey, addedAt, position) VALUES ($id, ?, 3, 2)", arrayOf(channel(4)[0]))
            graph.settings.update { it.copy(bannerTimeoutMs = 6_000) }
            log("phone sent: ${graph.deviceSync.syncNow(SyncDirection.AUTO)}")
        }
    }

    /** Step 3, the TV: the phone's favourite and setting came; its own renamed, renumbered and hidden channels are kept. */
    @Test
    fun tvCheck() {
        val result = runBlocking { graph.deviceSync.syncNow() }
        log("tv sync: $result devices=${graph.deviceSync.cloudDevices.value.map { it.name + " seen " + it.seenAt }}")
        assertEquals("the phone's favourite", 3, favourites())
        assertEquals("the phone's setting", 6_000, settings().bannerTimeoutMs)
        assertEquals("kept: renamed", "Renamed by TV", channel(1)[1])
        assertEquals("kept: renumbered", "77", channel(2)[2])
        assertEquals("kept: hidden", "1", channel(3)[3])
        assertEquals("kept: the TV's own buffer", BufferPreset.LARGE, settings().bufferPreset)
        assertEquals("kept: the TV's login", "tvpass", runBlocking { graph.db.playlists().all() }.single { it.name == "Living room" }.xtreamPass)
        assertEquals(2, graph.deviceSync.cloudDevices.value.size)
        // Settings → Sync on the TV: the code and both devices.
        runBlocking { graph.settings.update { it.copy(startFullscreen = false) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_settings") }
        rule.onNodeWithTag("rail_settings").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag("section_sync").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sync_cloud_device_1") }
        rule.onNodeWithTag("sync_cloud_device_1").performScrollTo()
        shot("live_tv_devices")
    }

    /** Step 4, the TV: the code is deleted from the relay; the phone then stops on its next sync. */
    @Test
    fun tvDelete() {
        assertTrue(runBlocking { graph.deviceSync.deleteCloud() })
        log("deleted; tv mode=${settings().syncMode}")
    }

    /** Step 5, the phone: its next sync finds the code deleted, stops, and Settings says why. */
    @Test
    fun phoneAfterDelete() {
        val result = runBlocking { graph.deviceSync.syncNow() }
        log("phone after delete: $result ${graph.deviceSync.lastProblem.value?.first} mode=${settings().syncMode}")
        assertEquals(app.tiviate.data.backup.SyncResult.FAILED, result)
        assertEquals(app.tiviate.data.backup.SyncProblem.CODE_CHANGED, graph.deviceSync.lastProblem.value?.first)
        assertEquals("off" to null, settings().let { it.syncMode to it.syncCloudCode })
    }

    private companion object {
        const val PORT = 47213
    }
}

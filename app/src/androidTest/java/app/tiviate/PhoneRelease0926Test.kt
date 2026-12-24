package app.tiviate

import android.app.UiAutomation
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
import app.tiviate.data.SyncProgress
import app.tiviate.data.backup.CloudStore
import app.tiviate.data.backup.SyncCode
import app.tiviate.data.backup.needsLogin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 0.9.26 on a phone (-e phone true): "Restore with a sync code" on the first screen, typed, upright and sideways. */
@RunWith(AndroidJUnit4::class)
class PhoneRelease0926Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val relay = CloudStore.server

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        fixtures = FixtureServer().start()
        CloudStore.server = fixtures.url("/").trimEnd('/')
    }

    @After
    fun tearDown() {
        CloudStore.server = relay
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(800)
    }

    private fun restoresFromATypedCode(rotation: Int, name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(rotation)
        val code = runBlocking {
            val id = graph.playlists.addXtream("Bedroom", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val code = SyncCode.new()
            graph.deviceSync.cloudStore(code, "tablet").create(graph.deviceSync.side.snapshot())
            graph.db.clearAllTables()
            code
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_sync_code") }
        // Sideways the first screen may not scroll: then the button is in view already.
        runCatching { rule.onNodeWithTag("welcome_sync_code").performScrollTo() }
        rule.onNodeWithTag("welcome_sync_code").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sync_cloud_join_code_input") }
        rule.onNodeWithTag("sync_cloud_join_code_input").performTextInput(SyncCode.pretty(code))
        shot("${name}_typed")
        rule.onNodeWithTag("sync_cloud_join").performClick()
        rule.waitUntil(30_000) { rule.onAllNodesWithTagExists("sync_cloud_login_0") }
        shot("${name}_logins")
        assertTrue(runBlocking { graph.db.playlists().all() }.single().needsLogin)
        assertEquals(code, runBlocking { graph.settings.settings.first() }.syncCloudCode)
    }

    @Test
    fun upright() = restoresFromATypedCode(UiAutomation.ROTATION_FREEZE_0, "phone_sync_code")

    @Test
    fun sideways() = restoresFromATypedCode(UiAutomation.ROTATION_FREEZE_90, "phone_sync_code_side")
}

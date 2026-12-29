package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.GuideStyle
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The classic cable box style is for TVs: a phone keeps its own guide and has no setting for it. */
@RunWith(AndroidJUnit4::class)
class PhoneGuideStyleTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(1_200)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/$name.png").close()
        Thread.sleep(800)
    }

    @Test
    fun aPhoneKeepsItsOwnGuide() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        runBlocking {
            val id = graph.playlists.addM3uUrl("My IPTV", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, guideStyle = GuideStyle.CABLE) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_home") }
        rule.onNodeWithTag("tab_guide").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_guide") }
        assertFalse(rule.onAllNodesWithTagExists("guide_cable_top"))
        shot("phone-guide")
        rule.onNodeWithTag("tab_settings").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("section_appearance").performClick()
        rule.waitForIdle()
        assertFalse(rule.onAllNodesWithTagExists("setting_guide_style"))
        shot("phone-settings")
    }
}

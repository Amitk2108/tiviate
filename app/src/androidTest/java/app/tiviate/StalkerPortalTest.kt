package app.tiviate

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A Stalker portal added on the TV: its channels load in their genres, and each play asks the portal for a fresh link. */
@RunWith(AndroidJUnit4::class)
class StalkerPortalTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val fixtures = FixtureServer().start()

    @After
    fun tearDown() = fixtures.shutdown()

    @Test
    fun aPortalAddedOnTheTvPlaysItsChannels() {
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_screen") }
        rule.onNodeWithTag("welcome_stalker").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("field_portal") }
        rule.onNodeWithTag("field_portal").activate()
        rule.onNodeWithTag("field_portal_input").performTextInput(fixtures.url("/c/"))
        rule.onNodeWithTag("field_mac").activate()
        rule.onNodeWithTag("field_mac_input").performTextInput("00-1a-79-00-00-01") // written any common way
        rule.onNodeWithTag("save_playlist").activate()

        rule.waitUntil(30_000) { rule.onAllNodesWithTagExists("guide_screen") }
        val graph = (rule.activity.application as TiviateApp).graph
        rule.waitUntil(10_000) { rule.textExists(fixtures.channelNames.first()) }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitUntil(5_000) { graph.player.current.value?.name == fixtures.channelNames.first() }
        assertTrue("the channel's own link is the portal's", graph.player.current.value!!.streamUrl.startsWith("stalker://"))
        assertTrue("the portal made the link (with the token)", "create_link" in fixtures.stalkerActions)
        assertTrue("its genres are the groups", graph.player.current.value!!.groupName == "News & Sports")
    }

    /** GitHub #109: a portal with its own username and password, typed in the form, logs in and plays. */
    @Test
    fun aPortalWithAUsernameAndPasswordLogsIn() {
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_screen") }
        rule.onNodeWithTag("welcome_stalker").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("field_portal") }
        rule.onNodeWithTag("field_portal").activate()
        rule.onNodeWithTag("field_portal_input").performTextInput(fixtures.url("/c/"))
        rule.onNodeWithTag("field_mac").activate()
        rule.onNodeWithTag("field_mac_input").performTextInput("00:1A:79:00:00:01")
        rule.onNodeWithTag("field_stalker_login").activate()
        rule.onNodeWithTag("field_stalker_login_input").performTextInput("user")
        rule.onNodeWithTag("field_stalker_password").activate()
        rule.onNodeWithTag("field_stalker_password_input").performTextInput("pass")
        rule.onNodeWithTag("save_playlist").activate()
        rule.waitUntil(30_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(10_000) { rule.textExists(fixtures.channelNames.first()) }
        assertTrue("it logged in", "do_auth" in fixtures.stalkerActions)
    }
}

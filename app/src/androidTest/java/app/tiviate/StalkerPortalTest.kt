package app.tiviate

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertFalse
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

    private fun addPortal(): AppGraph {
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_screen") }
        rule.onNodeWithTag("welcome_stalker").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("field_portal") }
        rule.onNodeWithTag("field_portal").activate()
        rule.onNodeWithTag("field_portal_input").performTextInput(fixtures.url("/c/"))
        rule.onNodeWithTag("field_mac").activate()
        rule.onNodeWithTag("field_mac_input").performTextInput("00:1A:79:00:00:01")
        rule.onNodeWithTag("save_playlist").activate()
        rule.waitUntil(30_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(10_000) { rule.textExists(fixtures.channelNames.first()) }
        return (rule.activity.application as TiviateApp).graph
    }

    /** GitHub #108: a portal's films and series come into Movies & Series; a film and an episode play through the portal's links. */
    @Test
    fun aPortalsFilmsAndSeriesComeIntoTheLibraryAndPlay() {
        val graph = addPortal()
        val id = kotlinx.coroutines.runBlocking { graph.settings.settings.first().activePlaylistId }!!
        rule.waitUntil(30_000) { kotlinx.coroutines.runBlocking { graph.db.vod().movie(id, 501) != null && graph.db.vod().seriesItem(id, 7) != null } }
        val p = kotlinx.coroutines.runBlocking { graph.playlists.get(id) }!!
        val film = kotlinx.coroutines.runBlocking { graph.db.vod().movie(id, 501) }!!
        assertTrue("in its group", film.category == "Portal Action")
        rule.runOnUiThread { graph.library.moviePlay(p, film, 0).let { graph.player.playVod(it.url, it.itemKey, 0, it.userAgent) } }
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        assertTrue("the portal made the film's link", "vod/create_link" in fixtures.stalkerCalls)
        val episodes = kotlinx.coroutines.runBlocking { graph.library.seriesInfo(p, 7).episodes }
        assertTrue("three episodes in season 1", episodes.map { it.season to it.episode } == listOf(1 to 1, 1 to 2, 1 to 3))
    }

    /** GitHub #111: a portal channel with an archive plays an aired programme through the portal's guide and tv_archive. */
    @Test
    fun aPortalChannelsArchivePlays() {
        val graph = addPortal()
        val id = kotlinx.coroutines.runBlocking { graph.settings.settings.first().activePlaylistId }!!
        val channel = kotlinx.coroutines.runBlocking { graph.db.channels().allInPlaylist(id) }.first { it.name == fixtures.channelNames.first() }
        assertTrue("its archive is the portal's", channel.catchupType == "stalker" && channel.catchupDays == 3)
        val hour = 3_600_000L
        val start = (System.currentTimeMillis() / hour - 3) * hour // three hours ago, on the hour
        val p = kotlinx.coroutines.runBlocking { graph.playlists.get(id) }
        var played = false
        rule.runOnUiThread { played = graph.player.playCatchup(channel, p, "Aired", start, start + hour) }
        assertTrue(played)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        assertTrue(fixtures.stalkerCalls.toString(), "epg/get_simple_data_table" in fixtures.stalkerCalls && "tv_archive/create_link" in fixtures.stalkerCalls)
    }

    /** GitHub #142 (beliakof-maker): a week-long archive showed a day; the earlier days come from the portal for the channel. */
    @Test
    fun aPortalChannelsArchiveListsItsEarlierDays() {
        val graph = addPortal()
        rule.waitUntil(30_000) { rule.textExists("Portal ${fixtures.channelNames.first()} 1") } // the portal's guide is in
        val id = kotlinx.coroutines.runBlocking { graph.settings.settings.first().activePlaylistId }!!
        val channel = kotlinx.coroutines.runBlocking { graph.db.channels().allInPlaylist(id) }.first { it.name == fixtures.channelNames.first() }
        val ref = channel.epgRef!!
        val twoDaysAgo = System.currentTimeMillis() - 2 * 86_400_000L
        fun around() = kotlinx.coroutines.runBlocking { graph.db.epg().programmesFor(listOf(ref), twoDaysAgo - 3_600_000, twoDaysAgo + 3_600_000) }
        assertTrue("not in the portal's guide for all channels", around().isEmpty())
        assertTrue("added", kotlinx.coroutines.runBlocking { graph.stalkerPastDays.fill(channel, 3) })
        val then = around()
        assertTrue(then.toString(), then.isNotEmpty() && then.all { it.title.startsWith("Portal archive") })
        assertTrue("asked the portal for that channel's days", "epg/get_simple_data_table" in fixtures.stalkerCalls)
        assertFalse("once per guide update", kotlinx.coroutines.runBlocking { graph.stalkerPastDays.fill(channel, 3) })
    }

    /** GitHub #142, report 322: a portal added without a guide link shows its own guide in the TV guide. */
    @Test
    fun aPortalsOwnGuideFillsTheTvGuide() {
        addPortal()
        rule.waitUntil(30_000) { rule.textExists("Portal ${fixtures.channelNames.first()} 1") }
        assertTrue(fixtures.stalkerCalls.toString(), "itv/get_epg_info" in fixtures.stalkerCalls)
        rule.waitForIdle()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/portal_guide.png").close()
        Thread.sleep(800)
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

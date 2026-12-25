package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.AppSettings
import app.tiviate.data.MetaEndpoints
import app.tiviate.data.Parental
import app.tiviate.data.PlaylistRepository
import app.tiviate.data.SettingsStore
import app.tiviate.data.SportsDay
import app.tiviate.data.SportsEndpoints
import app.tiviate.data.SportsPicks
import app.tiviate.data.SyncProgress
import app.tiviate.data.Why
import app.tiviate.data.ai.AiService
import app.tiviate.data.backup.CloudMissing
import app.tiviate.data.backup.CloudStore
import app.tiviate.data.backup.LinkCode
import app.tiviate.data.backup.SyncCode
import app.tiviate.data.update.WhatsNew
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
 * 0.9.28 on the TV: Ask Tiviate past a retired model, Look for more sound tracks, a channel's own HLS link, Settings'
 * folded playlist choices and search, What's New, demo channels, own groups across playlists, a locked playlist, one-time
 * link codes, the network folder's password, IntroDB off, and Sports' standings, This game and remembered channel picks.
 * The database upgrade 12 → 13 is MigrationTest's.
 */
@RunWith(AndroidJUnit4::class)
class Release0928Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val relay = CloudStore.server
    private val espn = SportsEndpoints.espn
    private val cricket = SportsEndpoints.cricket
    private val standings = SportsEndpoints.standings
    private val tmdb = MetaEndpoints.tmdb
    private val tmdbImages = MetaEndpoints.tmdbImages
    private val omdb = MetaEndpoints.omdb
    private val openSubtitles = MetaEndpoints.openSubtitles
    private val introDb = MetaEndpoints.introDb

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        // Never a real service from a test: the relay, ESPN, TMDB and IntroDB are the fixture's.
        CloudStore.server = fixtures.url("/").trimEnd('/')
        SportsEndpoints.espn = fixtures.url("/espn")
        SportsEndpoints.cricket = fixtures.url("/espn/cricket/scorepanel")
        SportsEndpoints.standings = fixtures.url("/standings")
        MetaEndpoints.tmdb = fixtures.url("/tmdb/3").trimEnd('/')
        MetaEndpoints.tmdbImages = fixtures.url("/img").trimEnd('/')
        MetaEndpoints.omdb = fixtures.url("/omdb").trimEnd('/')
        MetaEndpoints.openSubtitles = fixtures.url("/os/api/v1").trimEnd('/')
        MetaEndpoints.introDb = fixtures.url("/introdb").trimEnd('/')
    }

    @After
    fun tearDown() {
        CloudStore.server = relay
        SportsEndpoints.espn = espn
        SportsEndpoints.cricket = cricket
        SportsEndpoints.standings = standings
        MetaEndpoints.tmdb = tmdb
        MetaEndpoints.tmdbImages = tmdbImages
        MetaEndpoints.omdb = omdb
        MetaEndpoints.openSubtitles = openSubtitles
        MetaEndpoints.introDb = introDb
        scenario?.close()
        fixtures.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(800)
    }

    private fun settingsNow() = runBlocking { graph.settings.settings.first() }

    private fun exists(tag: String) = rule.onAllNodesWithTagExists(tag)

    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isSuccess

    private fun addM3u(name: String, path: String = "/list.m3u"): Long = runBlocking {
        val id = graph.playlists.addM3uUrl(name, fixtures.url(path), null, null)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        id
    }

    /** Fullscreen on [active]'s first channel, playing. */
    private fun launch(active: Long, configure: (AppSettings) -> AppSettings = { it }) {
        runBlocking { graph.settings.update { configure(it.copy(activePlaylistId = active, startFullscreen = true)) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.current.value?.playlistId == active && graph.player.engine.state.value.isPlaying && exists("player_screen") }
        rule.waitForIdle()
    }

    /** Fullscreen → the categories → Settings. */
    private fun openSettings() {
        rule.openCategories()
        rule.downUntilFocused("Settings")
        Remote.ok()
        rule.waitUntil(5_000) { exists("settings_screen") }
        rule.waitForIdle()
    }

    /** Fullscreen → the guide → its groups. */
    private fun openGuideGroups() {
        Remote.right()
        rule.waitUntil(5_000) { exists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { exists("guide_groups") }
        rule.waitForIdle()
    }

    /** Fullscreen → the guide → its side menu → Sports. */
    private fun openSports() {
        openGuideGroups()
        Remote.left()
        rule.waitUntil(3_000) { exists("rail_sports") }
        rule.waitForIdle()
        rule.downToRail("rail_sports")
        rule.onNodeWithTag("rail_sports").assertIsFocused()
        Remote.ok()
        rule.waitUntil(5_000) { exists("sports_screen") }
    }

    /** The option cards' row brought to [tag]'s card (the row composes only what is in view). */
    private fun scrollToCard(tag: String) {
        val rows = rule.onAllNodes(hasScrollToKeyAction() and hasAnyAncestor(hasTestTag("options_panel")))
        val count = rows.fetchSemanticsNodes().size
        check((0 until count).any { i -> runCatching { rows[i].performScrollToKey(tag) }.isSuccess }) { "no $tag among the options" }
        rule.waitForIdle()
    }

    // ---- Ask Tiviate: a retired model (reports 417, 423-428) ----

    /** Gemini with its retired 2.5 Flash chosen, then fullscreen → guide → side menu → Ask Tiviate. */
    private fun openAssistant(working: Set<String>) {
        fixtures.geminiWorking = working
        val id = addM3u("Fixture")
        runBlocking {
            graph.settings.update {
                it.copy(aiService = AiService.GEMINI, aiKey = "test-key", aiAddress = fixtures.url("/gemini/v1"), aiModel = "models/gemini-2.5-flash")
            }
        }
        graph.assistant.newConversation()
        launch(id)
        openGuideGroups()
        Remote.left()
        rule.waitUntil(3_000) { exists("rail_assistant") }
        rule.waitForIdle()
        repeat(4) { if (!focused("rail_assistant")) { Remote.up(); rule.waitForIdle() } } // just above TV
        rule.onNodeWithTag("rail_assistant").assertIsFocused()
        Remote.ok()
        rule.waitUntil(5_000) { exists("assistant_screen") }
        rule.waitForIdle()
    }

    private fun askAssistant(text: String) {
        rule.onNodeWithTag("assistant_field_input").performTextInput(text)
        rule.onNodeWithTag("assistant_send").activate()
    }

    /** The service says the model is gone and names another: that one answers, and is kept for the next questions. */
    @Test
    fun aRetiredModelGivesWayToTheOneTheServiceNames() {
        openAssistant(working = setOf("models/gemini-3.5-flash-lite"))
        askAssistant("hi")
        rule.waitUntil(20_000) { rule.textExists("Hello from the new model.") }
        assertEquals(listOf("models/gemini-2.5-flash", "models/gemini-3.5-flash-lite"), fixtures.geminiAsked.toList())
        assertEquals("kept", "models/gemini-3.5-flash-lite", settingsNow().aiModel)
        assertFalse(exists("assistant_pick_model"))
        shot("assistant_retired_model")
    }

    /** No model of the service works: a few are tried, then "Choose another model" opens Settings with the model list. */
    @Test
    fun whenNoModelWorksChooseAnotherModelOpensTheModelList() {
        openAssistant(working = emptySet())
        askAssistant("hi")
        rule.waitUntil(30_000) { exists("assistant_pick_model") }
        assertTrue("a few models tried, not the whole list: ${fixtures.geminiAsked}", fixtures.geminiAsked.size in 2..4)
        shot("assistant_choose_model")
        rule.onNodeWithTag("assistant_pick_model").activate()
        rule.waitUntil(15_000) { exists("settings_screen") && exists("ai_model_dialog") }
        rule.waitUntil(5_000) { exists("choice_models/gemini-3.8-flash") }
        shot("assistant_model_list")
    }

    // ---- Audio: Look for more sound tracks (reports 421, 422) ----

    /** A live HLS channel showing one sound track (or none): the Audio list offers to look for more, which turns the setting on. */
    @Test
    fun theAudioListOffersToLookForMoreSoundTracksOnAnHlsChannel() {
        launch(addM3u("Live", "/ignores.m3u"))
        assertFalse(settingsNow().hlsAllAudio)
        Remote.down()
        rule.waitUntil(5_000) { exists("options_panel") }
        rule.waitForIdle()
        scrollToCard("option_audio")
        rule.onNodeWithTag("option_audio").activate()
        rule.waitUntil(5_000) { exists("track_dialog") && exists("choice_Look for more sound tracks") }
        shot("audio_look_for_more")
        rule.onNodeWithTag("choice_Look for more sound tracks").activate()
        rule.waitUntil(5_000) { settingsNow().hlsAllAudio }
        rule.waitUntil(5_000) { !exists("track_dialog") }
    }

    // ---- A channel's own HLS link as an M3U link (an email) ----

    @Test
    fun aChannelsOwnHlsLinkAddedAsAPlaylistIsOneChannelThatPlays() {
        val link = fixtures.url("/hls/master.m3u8")
        val id = addM3u("My Channel", "/hls/master.m3u8")
        val channels = runBlocking { graph.db.channels().allInPlaylist(id) }
        assertEquals("the stream's variants aren't channels: $channels", 1, channels.size)
        assertEquals("My Channel", channels[0].name)
        assertEquals(link, channels[0].streamUrl)
        launch(id)
        assertEquals("My Channel", graph.player.current.value?.name)
        shot("own_hls_link_plays")
    }

    // ---- Settings → Playlists: More choices (Reddit) ----

    @Test
    fun aPlaylistsLessUsedChoicesFoldUnderMoreChoices() {
        val first = addM3u("First")
        addM3u("Second")
        launch(first)
        openSettings()
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(5_000) { exists("playlist_more_0") && exists("playlist_more_1") }
        for (tag in listOf("playlist_refresh_0", "playlist_use_1", "playlist_refresh_1")) assertTrue("$tag stays in view", exists(tag))
        for (tag in listOf("playlist_edit_0", "playlist_names_0", "playlist_lock_0", "playlist_delete_0")) assertFalse("$tag is folded", exists(tag))
        shot("playlists_folded")
        rule.onNodeWithTag("playlist_more_0").activate()
        rule.waitUntil(3_000) { exists("playlist_edit_0") }
        for (tag in listOf("playlist_names_0", "playlist_lock_0", "playlist_delete_0")) assertTrue("$tag shows", exists(tag))
        assertFalse("the other playlist stays folded", exists("playlist_edit_1"))
        assertTrue(rule.textExists("Fewer choices"))
        shot("playlists_more_choices")
    }

    // ---- Settings search ----

    @Test
    fun settingsSearchFindsASettingAndChoosingItFocusesItsRow() {
        launch(addM3u("Fixture"))
        openSettings()
        rule.onNodeWithTag("settings_search").activate()
        rule.onNodeWithTag("settings_search_input").performTextInput("buffer size")
        rule.waitUntil(5_000) { exists("settings_result_0") }
        shot("settings_search_results")
        rule.onNodeWithTag("settings_result_0").activate()
        rule.waitUntil(5_000) { focused("setting_buffer") }
        assertFalse("the results make way for the section", exists("settings_result_0"))
        shot("settings_search_focused")
    }

    // ---- What's New ----

    /**
     * An update from the version before: What's New once, OK closes it, not again. A fresh install (nothing seen, never
     * updated) can't be made on a test device, whose test APK is always installed over the last: WhatsNewTest covers it.
     */
    @Test
    fun whatsNewShowsOnceAfterAnUpdate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val items = WhatsNew.items(context.assets.open(WhatsNew.ASSET).bufferedReader().use { it.readText() }, BuildConfig.VERSION_NAME)
        assumeTrue("whats_new.json has nothing for ${BuildConfig.VERSION_NAME} yet: its entry comes with the version bump", items.isNotEmpty())
        runBlocking { graph.settings.update { it.copy(seenVersionCode = BuildConfig.VERSION_CODE - 1) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { exists("whats_new") }
        assertTrue(rule.textExists(items.first().title))
        shot("whats_new")
        rule.onNodeWithTag("whats_new_ok").activate()
        rule.waitUntil(3_000) { !exists("whats_new") }
        assertEquals(BuildConfig.VERSION_CODE, settingsNow().seenVersionCode)
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { exists("welcome_screen") }
        Thread.sleep(2_000)
        assertFalse("once only", exists("whats_new"))
    }

    // ---- Welcome: demo channels ----

    /** The demo playlist comes from the app's own file; its films are on the internet (Blender Foundation), so playing isn't checked here. */
    @Test
    fun demoChannelsFromTheWelcomeScreenAddAPlaylistOfFiveFilms() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { exists("welcome_demo") }
        shot("welcome_demo")
        rule.onNodeWithTag("welcome_demo").activate()
        rule.waitUntil(20_000) {
            runBlocking { graph.db.playlists().all().singleOrNull()?.let { graph.db.channels().allInPlaylist(it.id).size } } == 5
        }
        val demo = runBlocking { graph.db.playlists().all() }.single()
        assertEquals(PlaylistRepository.DEMO_URI, demo.url)
        assertTrue(runBlocking { graph.db.channels().allInPlaylist(demo.id) }.any { it.name.startsWith("Big Buck Bunny") })
    }

    // ---- Own groups across playlists (database v13) ----

    /** A group with channels of two playlists shows in both; a playlist's own group stays in it. */
    @Test
    fun ownGroupsShowInThePlaylistsTheirChannelsComeFrom() {
        val first = addM3u("First")
        val second = addM3u("Second")
        runBlocking {
            val a = graph.db.channels().allInPlaylist(first)
            val b = graph.db.channels().allInPlaylist(second)
            val own = graph.channels.createCustomGroup(first, "Only First")!!
            graph.channels.addToCustomGroup(own, first, listOf(a.first { it.name == "Aurora News" }.stableKey))
            val mixed = graph.channels.createCustomGroup(first, "Mixed Picks")!!
            graph.channels.addToCustomGroup(mixed, first, listOf(a.first { it.name == "Beacon Sports" }.stableKey))
            graph.channels.addToCustomGroup(mixed, second, listOf(b.first { it.name == "Cobalt Movies" }.stableKey))
        }
        launch(second)
        openGuideGroups()
        rule.waitUntil(5_000) { exists("group_Mixed Picks") }
        assertFalse("the first playlist's own group stays there", exists("group_Only First"))
        shot("own_groups_second_playlist")
        // The first playlist lists both (Tiviate resumes its last channel once per start, so no second launch here).
        val shownInFirst = runBlocking { graph.channels.customGroupsIn(first).first() }.map { it.name }.toSet()
        assertEquals(setOf("Only First", "Mixed Picks"), shownInFirst)
    }

    // ---- Lock a playlist with the PIN ----

    @Test
    fun switchingToALockedPlaylistAsksForThePin() {
        val first = addM3u("First")
        val locked = addM3u("Locked")
        launch(first) { it.copy(pinHash = Parental.hash("2468"), lockedPlaylists = setOf(locked.toString())) }
        openSettings()
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(5_000) { exists("playlist_use_1") }
        rule.onNodeWithTag("playlist_use_1").activate()
        rule.waitUntil(5_000) { exists("pin_dialog") }
        assertTrue(rule.textExists("This playlist is locked"))
        assertEquals("nothing changes before the PIN", first, settingsNow().activePlaylistId)
        shot("locked_playlist_pin")
        listOf(KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_8).forEach { Remote.press(it) }
        rule.waitUntil(10_000) { !exists("pin_dialog") && settingsNow().activePlaylistId == locked }
        rule.waitUntil(15_000) { graph.player.current.value?.playlistId == locked }
    }

    // ---- Sync: one-time link codes ----

    /** Settings → Sync makes a link code; a new device joins with it once (it carries the sync code); a second use fails. */
    @Test
    fun aOneTimeLinkCodeBringsTheSyncCodeOnce() {
        val id = addM3u("Living room")
        val code = SyncCode.new()
        runBlocking { graph.deviceSync.cloudStore(code, "living-room").create(graph.deviceSync.side.snapshot()) }
        launch(id) { it.copy(syncMode = "cloud", syncCloudCode = code) }
        openSettings()
        rule.onNodeWithTag("section_sync").activate()
        rule.waitUntil(10_000) { exists("sync_cloud_link") }
        rule.onNodeWithTag("sync_cloud_link").performScrollTo().activate()
        rule.waitUntil(15_000) { exists("sync_cloud_link_code") }
        val link = LinkCode.parse(rule.textOf("sync_cloud_link_code"))!!
        assertEquals("sealed on the relay", 1, synchronized(fixtures.links) { fixtures.links.size })
        shot("sync_link_code")
        scenario?.close()
        scenario = null
        // A new device: sync off first, so nothing sends the emptied setup under the code.
        runBlocking {
            graph.settings.update { it.copy(syncMode = "off", syncCloudCode = null, syncBases = null, activePlaylistId = null, lastChannelKey = null) }
            graph.db.clearAllTables()
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { exists("welcome_sync_code") }
        rule.onNodeWithTag("welcome_sync_code").activate()
        rule.waitUntil(5_000) { exists("phone_code") }
        assertEquals(200, rule.sendFromPhone("sync_code" to LinkCode.pretty(link).lowercase()))
        rule.waitUntil(30_000) { settingsNow().syncCloudCode == code && runBlocking { graph.db.playlists().all() }.size == 1 }
        assertTrue("used up on the relay", synchronized(fixtures.links) { fixtures.links.isEmpty() })
        val again = runCatching { runBlocking { graph.deviceSync.takeCloudLink(link) } }.exceptionOrNull()
        assertTrue("a second use fails: $again", again is CloudMissing)
    }

    // ---- Network folder (SMB) for recordings: no server here, only its settings ----

    @Test
    fun theNetworkFolderPasswordStaysMasked() {
        val secret = "pa55-secret"
        launch(addM3u("Fixture"))
        openSettings()
        rule.onNodeWithTag("section_recording").activate()
        rule.waitUntil(5_000) { exists("setting_nas") }
        assertFalse("its rows wait for the switch", exists("setting_nas_password"))
        rule.onNodeWithTag("setting_nas").performScrollTo().activate()
        rule.waitUntil(5_000) { settingsNow().nas.nasEnabled && exists("setting_nas_password") }
        runBlocking { graph.settings.update { it.copy(nas = it.nas.copy(nasHost = "nas.invalid", nasShare = "Recordings", nasPass = secret)) } }
        val row = hasTestTag("setting_nas_password") and hasAnyDescendant(hasText("••••••"))
        rule.waitUntil(5_000) { rule.onAllNodes(row, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("the row doesn't show it", rule.textExists(secret))
        rule.onNodeWithTag("setting_nas_password").performScrollTo().activate()
        rule.waitUntil(5_000) { exists("setting_nas_dialog_field_input") }
        val field = rule.onNodeWithTag("setting_nas_dialog_field_input").fetchSemanticsNode()
        assertTrue("typed as a password", SemanticsProperties.Password in field.config)
        assertTrue("device only: never in a backup or a synced setup", SettingsStore.deviceOnly("nas_pass"))
        shot("network_folder_password")
    }

    // ---- Skip intro times from IntroDB (off by default) ----

    /** Movies & Series → (Series) → search [name] → its page. */
    private fun openSeries(name: String) {
        openGuideGroups()
        Remote.left()
        rule.waitUntil(3_000) { exists("rail_library") }
        rule.waitForIdle()
        rule.downToRail("rail_library")
        Remote.ok()
        rule.waitUntil(5_000) { exists("library_screen") }
        rule.onNodeWithTag("library_tab_series").activate()
        rule.onNodeWithTag("library_search_input").performTextInput(name)
        val first = hasTestTag("library_item_0") and hasAnyDescendant(hasText(name, substring = true))
        rule.waitUntil(5_000) { rule.onAllNodes(first, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("library_item_0").activate()
        rule.waitUntil(5_000) { exists("library_details") }
    }

    /** An episode plays with IntroDB off: nothing is asked of it. Turned on, the same episode asks (so the switch is what stops it). */
    @Test
    fun withIntroDbOffNothingIsAskedOfIt() {
        val id = runBlocking {
            val id = graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            id
        }
        rule.waitUntil(15_000) { runBlocking { graph.library.count(id).first() } == FixtureServer.LIBRARY_COUNT }
        launch(id) { it.copy(tmdbKey = "good-key", introDb = false) }
        openSeries("Agent 327")
        rule.waitUntil(5_000) { exists("series_episode_0") }
        rule.onNodeWithTag("series_episode_0").activate()
        rule.waitUntil(15_000) { exists("vod_player") && graph.player.engine.state.value.isPlaying }
        Thread.sleep(3_000)
        assertEquals("IntroDB is never asked while off", 0, fixtures.introDbRequests.get())
        assertFalse(exists("vod_skip_intro"))
        runBlocking { graph.settings.update { it.copy(introDb = true) } }
        rule.waitUntil(10_000) { fixtures.introDbRequests.get() >= 1 }
    }

    // ---- Sports: standings, This game, remembered channel picks (fake ESPN on the fixture) ----

    private fun withScores(s: AppSettings) = s.copy(sports = s.sports.copy(sportsScores = true, sportsLeagues = setOf("soccer/eng.1")))

    /** Sports → Standings shows the league's table; hold OK on a team → Follow adds it to My teams. */
    @Test
    fun standingsOpenFromSportsAndHoldingOkFollowsATeam() {
        launch(addM3u("Fixture"), ::withScores)
        openSports()
        rule.waitUntil(10_000) { exists("sports_standings_open") }
        rule.onNodeWithTag("sports_standings_open").performScrollTo().activate()
        rule.waitUntil(10_000) { exists("sports_standings") && exists("standings_row_359") && exists("standings_row_363") }
        rule.waitForIdle()
        shot("sports_standings")
        // Down from the league chips to the first team, Arsenal.
        repeat(4) { if (!focused("standings_row_359")) { Remote.down(); rule.waitForIdle() } }
        rule.onNodeWithTag("standings_row_359").assertIsFocused()
        Remote.longOk()
        rule.waitUntil(5_000) { exists("standings_menu") }
        rule.waitForIdle()
        rule.waitUntil(3_000) { focused("choice_Follow Arsenal") }
        Remote.ok()
        rule.waitUntil(5_000) { settingsNow().sports.sportsTeams.any { it.startsWith("soccer/eng.1\u001F359\u001F") } }
        rule.waitUntil(5_000) { rule.textExists("Following Arsenal") }
        shot("sports_standings_followed")
    }

    /** On Beacon Sports, which shows Arsenal v Chelsea: the options have This game, listing Aurora News too, which plays on OK. */
    @Test
    fun thisGameInTheOptionsListsTheOtherChannelsShowingIt() {
        launch(addM3u("Fixture"), ::withScores)
        Remote.press(KeyEvent.KEYCODE_CHANNEL_UP)
        rule.waitUntil(10_000) { graph.player.current.value?.name == "Beacon Sports" && graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        // Looked up as the options open (the scores board): opened again if the board wasn't in yet.
        var found = false
        repeat(3) {
            if (found) return@repeat
            Remote.down()
            rule.waitUntil(5_000) { exists("options_panel") }
            found = runCatching { rule.waitUntil(10_000) { runCatching { scrollToCard("option_this_game") }.isSuccess } }.isSuccess
            if (!found) {
                Remote.back()
                rule.waitUntil(3_000) { !exists("options_panel") }
            }
        }
        assertTrue("This game is among the options", found)
        shot("this_game_card")
        rule.onNodeWithTag("option_this_game").activate()
        rule.waitUntil(5_000) { exists("this_game_dialog") && exists("choice_Aurora News") }
        shot("this_game_list")
        rule.onNodeWithTag("choice_Aurora News").activate()
        rule.waitUntil(10_000) { graph.player.current.value?.name == "Aurora News" }
    }

    /** Choose a channel remembers the pick for the game: it comes first ("Your pick") and plays at once on OK next time. */
    @Test
    fun chooseAChannelRemembersThePickForTheGame() {
        val pid = addM3u("Fixture")
        launch(pid, ::withScores)
        val channels = runBlocking { graph.db.channels().allInPlaylist(pid) }
        val aurora = channels.first { it.name == "Aurora News" }
        val beacon = channels.first { it.name == "Beacon Sports" }
        // Another channel first: choosing the one already playing goes fullscreen instead (as everywhere).
        rule.runOnIdle { graph.player.tune(beacon, null) }
        rule.waitUntil(10_000) { graph.player.current.value?.name == "Beacon Sports" }
        openSports()
        rule.waitUntil(10_000) { exists("sports_game_9001") && rule.textExists("Showing it") }
        rule.waitForIdle()
        rule.waitUntil(3_000) { focused("sports_game_9001") }
        Remote.ok()
        rule.waitUntil(5_000) { exists("sports_channels") && exists("choice_MAYBE · Aurora News") }
        rule.onNodeWithTag("choice_MAYBE · Aurora News").activate()
        rule.waitUntil(5_000) { graph.player.current.value?.name == "Aurora News" }
        rule.waitUntil(5_000) {
            settingsNow().sports.sportsPicks.mapNotNull(SportsPicks::decode).any { it.gameId == "9001" && it.playlistId == pid && it.stableKey == aurora.stableKey }
        }
        val game = runBlocking { graph.scores.board(pid, SportsDay.TODAY) }!!.let { b -> (b.mine + b.leagues.flatMap { it.second }).first { it.game.id == "9001" } }
        assertEquals("the pick first", aurora.stableKey, game.channels.first().channel.stableKey)
        assertEquals(Why.PICKED, game.channels.first().why)
        // Watching another channel, OK on the game plays the pick at once: no list to choose from again.
        rule.waitUntil(5_000) { !exists("sports_channels") }
        rule.runOnIdle { graph.player.tune(beacon, null) }
        rule.waitUntil(10_000) { graph.player.current.value?.name == "Beacon Sports" }
        Thread.sleep(1_500) // Sports reloads its board after a pick
        shot("pick_focus_check")
        rule.waitUntil(5_000) { focused("sports_game_9001") }
        Remote.ok()
        rule.waitUntil(10_000) { graph.player.current.value?.name == "Aurora News" }
        assertFalse("no list this time", exists("sports_channels"))
    }
}

package app.tiviate.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.ai.McpServer
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsTest {

    /** Reddit (n8th8n): what suits one box's decoders and speakers stays on it when devices sync; a backup keeps it. */
    @Test
    fun playbackHardwareSettingsStayOnTheirDevice() {
        listOf("tunneling", "prefer_software_decoder", "match_refresh_rate", "buffer_preset", "audio_passthrough", "audio_offset_ms").forEach {
            assertTrue(it, SettingsStore.syncLocal(it))
            assertFalse("$it is still in a backup", SettingsStore.deviceOnly(it))
        }
        assertFalse("favourites and looks still sync", SettingsStore.syncLocal("accent"))
    }

    /** Trakt and Simkl sign-ins and client IDs stay on the device that made them: out of backups, syncs and MCP snapshots. */
    @Test
    fun trackerSignInsStayOnTheirDevice() = runBlocking {
        listOf("trakt_account", "trakt_client_id", "simkl_account", "simkl_client_id").forEach { assertTrue(it, SettingsStore.deviceOnly(it)) }
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-trackers-${System.nanoTime()}.preferences_pb"))
        val account = TrackerAccount("token", "refresh", 5L, "me", "id")
        store.update { it.copy(watchSync = WatchSync(traktAccount = account.encode(), simklClientId = "mine")) }
        val raw = store.exportRaw()
        assertEquals(account, TrackerAccount.decode(raw["trakt_account"] as String))
        assertEquals("mine", raw["simkl_client_id"])
        assertEquals(account, TrackerAccount.decode(store.settings.first().watchSync.traktAccount))
        store.update { it.copy(watchSync = it.watchSync.copy(traktAccount = null)) }
        assertFalse("disconnecting removes it", "trakt_account" in store.exportRaw())
    }

    /** Crash report (0.8.0, an H96 box with a full disk): a setting that can't be saved is lost, not the app. */
    @Test
    fun aSettingThatCantBeSavedDoesNotCloseTiviate() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val notAFolder = File(context.filesDir, "plain-file-${System.nanoTime()}").apply { writeText("x") }
        val store = SettingsStore.forFile(File(notAFolder, "settings.preferences_pb")) // can't be written
        store.update { it.copy(numberEachGroup = true) } // must not throw
    }

    /** Owner (0.7.7): features most viewers never find in Settings are on, also on earlier installs, once. */
    /**
     * The JVM allows 255 parameter slots per method: past them AppSettings doesn't even load (ClassFormatError at start,
     * which the compiler doesn't catch). Its default-values constructor and copy() add a few. Room is kept for a release:
     * new groups of settings go in a nested class (as [SportsPrefs], [NasPrefs]).
     */
    @Test
    fun appSettingsStaysWellUnderTheJvmParameterLimit() {
        val slots = AppSettings::class.java.declaredConstructors.maxOf { c -> c.parameterTypes.sumOf { if (it == Long::class.javaPrimitiveType || it == Double::class.javaPrimitiveType) 2L else 1L } }
        assertTrue("AppSettings' constructor uses $slots of 255 slots: put new settings in a nested class", slots <= 240)
        assertEquals(AppSettings().sports.sportsScores, AppSettings().copy(goalAlerts = false).sports.sportsScores)
    }

    @Test
    fun usefulFeaturesAreOnAlsoForEarlierInstallsOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun AppSettings.allOn() = searchFavoritesFirst && showCatchupGroup && plainChannelNames && looseGuideMatch &&
            sports.sportsBestQuality && homeWatchNext && filmSpeed && downloads
        val fresh = SettingsStore.forFile(File(context.filesDir, "settings-on-${System.nanoTime()}.preferences_pb"))
        assertTrue("a new install", fresh.settings.first().allOn())

        val earlier = SettingsStore.forFile(File(context.filesDir, "settings-old-${System.nanoTime()}.preferences_pb"))
        // An earlier Tiviate saved every setting, these as off.
        earlier.importRaw(
            listOf("search_favorites_first", "show_catchup_group", "plain_channel_names", "loose_guide_match", "sports_best_quality",
                "home_watch_next", "film_speed", "downloads").associateWith { false } + mapOf("tunneling" to false),
        )
        earlier.turnOnNewDefaults()
        assertTrue("turned on once", earlier.settings.first().allOn())
        assertFalse("other settings stay", earlier.settings.first().tunneling)
        earlier.update { it.copy(downloads = false) } // the viewer turns one off again
        earlier.turnOnNewDefaults()
        assertFalse("not turned on twice", earlier.settings.first().downloads)
    }

    /**
     * Reddit (Cool_Preference4053, 7 Dec 2026): Settings drew its switches from the defaults first and the saved values a
     * moment later. The store remembers what it read last, for a screen's first frame.
     */
    @Test
    fun theLatestSettingsReadAreAtHandForAScreensFirstFrame() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-latest-${System.nanoTime()}.preferences_pb"))
        store.update { it.copy(playInSettings = true, confirmExit = false) }
        store.settings.first()
        assertTrue(store.latest.playInSettings)
        assertTrue(!store.latest.confirmExit)
    }

    @Test
    fun defaultsThenUpdatePersists() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.filesDir, "settings-test-${System.nanoTime()}.preferences_pb")
        val store = SettingsStore.forFile(file)

        val defaults = store.settings.first()
        assertNull(defaults.activePlaylistId)
        assertEquals(BufferPreset.MEDIUM, defaults.bufferPreset)
        assertFalse(defaults.tunneling)
        assertEquals(4_000, defaults.bannerTimeoutMs)
        assertFalse("TV-guide start is the default", defaults.startFullscreen)

        store.update { it.copy(activePlaylistId = 7, bufferPreset = BufferPreset.LARGE, lastChannelKey = "x:6775", lastGroup = "Sports") }
        val updated = store.settings.first()
        assertEquals(7L, updated.activePlaylistId)
        assertEquals(BufferPreset.LARGE, updated.bufferPreset)
        assertEquals("x:6775", updated.lastChannelKey)
        assertEquals("Sports", updated.lastGroup)

        store.update { it.copy(lastGroup = null) }
        assertNull(store.settings.first().lastGroup)
    }

    /** Fixed code (GitHub #140): off by default, saved as typed, and cleared back to a new random code. */
    @Test
    fun theFixedPhoneCodeIsSavedAndCleared() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-fixed-${System.nanoTime()}.preferences_pb"))
        assertNull("off by default", store.settings.first().phoneFixedCode)
        store.update { it.copy(phoneFixedCode = "123456") }
        assertEquals("123456", store.settings.first().phoneFixedCode)
        store.update { it.copy(phoneFixedCode = null) }
        assertNull(store.settings.first().phoneFixedCode)
    }

    /** Local MCP server (GitHub #140): off by default, configurable port, and kept device-local out of backups/sync. */
    @Test
    fun mcpSettingsAreOffByDefaultAndDeviceOnly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-mcp-${System.nanoTime()}.preferences_pb"))
        val d = store.settings.first()
        assertFalse("MCP server is off by default", d.mcpEnabled)
        assertFalse("Skill server is off by default", d.skillServerEnabled)
        assertEquals(McpServer.DEFAULT_PORT, d.mcpPort)
        assertTrue(SettingsStore.deviceOnly("mcp_enabled"))
        assertTrue(SettingsStore.deviceOnly("mcp_skill_enabled"))
        assertTrue(SettingsStore.deviceOnly("mcp_port"))

        store.update { it.copy(mcpEnabled = true, skillServerEnabled = true, mcpPort = 9090) }
        val updated = store.settings.first()
        assertTrue(updated.mcpEnabled)
        assertTrue(updated.skillServerEnabled)
        assertEquals(9090, updated.mcpPort)
    }

    @Test
    fun leftRightZapIsOffAndTheGuideOnByDefault() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-lr-${System.nanoTime()}.preferences_pb"))
        val d = store.settings.first()
        assertTrue(!d.leftRightZap && d.guideScreen && !d.leftToArchive && !d.invertChannelKeys && !d.okOpensChannelList)
        store.update { it.copy(leftRightZap = true, guideScreen = false, leftToArchive = true, invertChannelKeys = true, okOpensChannelList = true) }
        val s = store.settings.first()
        assertTrue(s.leftRightZap && !s.guideScreen && s.leftToArchive && s.invertChannelKeys && s.okOpensChannelList)
    }

    @Test
    fun highestQualityIsTheDefaultAndAutomaticIsKept() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-q-${System.nanoTime()}.preferences_pb"))
        assertTrue("best quality unless the viewer picks automatic", store.settings.first().highestQuality)
        store.update { it.copy(highestQuality = false) }
        assertTrue("automatic is remembered", !store.settings.first().highestQuality)
    }

    @Test
    fun b1SettingsHaveDefaultsAndPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-b1-${System.nanoTime()}.preferences_pb"))

        val d = store.settings.first()
        assertTrue("exit asks for a second Back", d.confirmExit)
        assertEquals(UpDownMode.UP_NEXT_DOWN_OPTIONS, d.upDownMode)
        assertNull(d.preferredAudioLanguage)
        assertFalse(d.subtitlesForAll)
        assertNull(d.preferredTextLanguage)
        assertFalse(d.ts.syncDvbSubtitles)
        assertTrue("plain TS links hand the decoder whole pictures", d.ts.wholePictures)
        assertFalse("two fields go together only where the app sees the need", d.ts.joinFields)
        assertFalse("every HLS sound track is off by default", d.hlsAllAudio)
        assertEquals(DisplayMode.FIT, d.displayMode)
        assertEquals(100, d.zoomPercent)
        assertFalse(d.autoStartOnBoot)
        assertEquals(1, d.epgPastDays)
        assertTrue(d.updateOnStart)
        assertEquals(12, d.updateIntervalHours)

        store.update {
            it.copy(
                confirmExit = false, upDownMode = UpDownMode.ZAP, preferredAudioLanguage = "hi", subtitlesForAll = true,
                preferredTextLanguage = "en", ts = TsReading(wholePictures = false, joinFields = true, syncDvbSubtitles = true), hlsAllAudio = true, displayMode = DisplayMode.RATIO_16_9, zoomPercent = 120, autoStartOnBoot = true,
                epgPastDays = 3, updateOnStart = false, updateIntervalHours = 24,
            )
        }
        val s = store.settings.first()
        assertFalse(s.confirmExit)
        assertEquals(UpDownMode.ZAP, s.upDownMode)
        assertEquals("hi", s.preferredAudioLanguage)
        assertTrue(s.subtitlesForAll)
        assertEquals("en", s.preferredTextLanguage)
        assertTrue(s.ts.syncDvbSubtitles)
        assertFalse(s.ts.wholePictures)
        assertTrue(s.ts.joinFields)
        assertTrue(s.hlsAllAudio)
        assertEquals(DisplayMode.RATIO_16_9, s.displayMode)
        assertEquals(120, s.zoomPercent)
        assertTrue(s.autoStartOnBoot)
        assertEquals(3, s.epgPastDays)
        assertFalse(s.updateOnStart)
        assertEquals(24, s.updateIntervalHours)

        store.update { it.copy(preferredAudioLanguage = null) }
        assertNull("Reset clears the language", store.settings.first().preferredAudioLanguage)
    }

    @Test
    fun bufferSizesSmallToVeryLarge() {
        assertEquals(listOf(5_000, 20_000, 750, 2_000), BufferPreset.SMALL.let { listOf(it.minMs, it.maxMs, it.startMs, it.restartMs) })
        assertEquals(listOf(15_000, 40_000, 1_500, 3_000), BufferPreset.MEDIUM.let { listOf(it.minMs, it.maxMs, it.startMs, it.restartMs) })
        assertEquals(listOf(30_000, 90_000, 2_500, 5_000), BufferPreset.LARGE.let { listOf(it.minMs, it.maxMs, it.startMs, it.restartMs) })
        assertEquals(listOf(60_000, 180_000, 4_000, 8_000), BufferPreset.VERY_LARGE.let { listOf(it.minMs, it.maxMs, it.startMs, it.restartMs) })
        assertEquals("older installs keep their choice", BufferPreset.LARGE, BufferPreset.fromStored("STABLE"))
        assertEquals(BufferPreset.SMALL, BufferPreset.fromStored("FAST"))
        assertEquals(BufferPreset.MEDIUM, BufferPreset.fromStored("NORMAL"))
        assertEquals(BufferPreset.MEDIUM, BufferPreset.fromStored(null))
    }

    @Test
    fun partlyDoneSettingsHaveDefaultsAndPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-pd-${System.nanoTime()}.preferences_pb"))
        val d = store.settings.first()
        assertEquals(50, d.recentCount)
        assertEquals(5, d.recentDelaySec)
        assertTrue(d.listShowProgramme)
        assertTrue(d.listShowDescription)
        assertEquals(GuideHighlight.ON_AIR, d.guideHighlight)
        assertEquals("an idle menu or list hides after 10 s (owner, GitHub discussion #42)", 10, d.panelTimeoutSec)
        assertEquals(emptyMap<String, DisplayMode>(), d.channelDisplayModes)

        store.update {
            it.copy(
                recentCount = 100, recentDelaySec = 10, listShowProgramme = false, listShowDescription = false,
                guideHighlight = GuideHighlight.PROGRESS, panelTimeoutSec = 20,
                channelDisplayModes = mapOf("1:x:9" to DisplayMode.RATIO_4_3, "1:t:abc|news" to DisplayMode.ZOOM),
            )
        }
        val s = store.settings.first()
        assertEquals(100, s.recentCount)
        assertEquals(10, s.recentDelaySec)
        assertFalse(s.listShowProgramme)
        assertFalse(s.listShowDescription)
        assertEquals(GuideHighlight.PROGRESS, s.guideHighlight)
        assertEquals(20, s.panelTimeoutSec)
        assertEquals(mapOf("1:x:9" to DisplayMode.RATIO_4_3, "1:t:abc|news" to DisplayMode.ZOOM), s.channelDisplayModes)
        assertEquals("a channel's own mode wins", DisplayMode.RATIO_4_3, s.displayModeFor("1:x:9"))
        assertEquals("others use the all-channels mode", DisplayMode.FIT, s.displayModeFor("1:x:10"))
    }

    @Test
    fun cardsAddedInAnUpdateKeepTheirDefaultPlace() {
        val defaults = listOf("channels", "guide", "pause", "audio")
        assertEquals(listOf("channels", "pause", "guide", "audio"), mergeCardOrder(listOf("pause", "guide", "audio"), defaults))
        assertEquals("unknown cards are dropped", listOf("channels", "guide", "pause", "audio"), mergeCardOrder(listOf("audio", "old"), defaults))
    }

    @Test
    fun sportsScoresAreOffAndTheLeaguesFollowTheCountryUntilPicked() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-sp-${System.nanoTime()}.preferences_pb"))
        val d = store.settings.first()
        assertFalse("nothing is asked of ESPN until turned on", d.sports.sportsScores)
        assertTrue("Sports shows until the viewer turns it off", d.showSports)
        store.update { it.copy(showSports = false) }
        assertFalse("off stays off", store.settings.first().showSports)
        store.update { it.copy(showSports = true) }
        assertNull("the country's leagues until the viewer picks", d.sports.sportsLeagues)
        assertEquals(emptySet<String>(), d.sports.sportsTeams)

        val arsenal = "soccer/eng.1\u001F359\u001FArsenal"
        store.update { it.copy(sports = it.sports.copy(sportsScores = true, sportsLeagues = setOf("racing/f1"), sportsTeams = setOf(arsenal))) }
        val s = store.settings.first()
        assertTrue(s.sports.sportsScores)
        assertEquals(setOf("racing/f1"), s.sports.sportsLeagues)
        assertEquals(setOf(arsenal), s.sports.sportsTeams)

        store.update { it.copy(sports = it.sports.copy(sportsLeagues = emptySet())) }
        assertEquals("every league turned off stays off", emptySet<String>(), store.settings.first().sports.sportsLeagues)
        store.update { it.copy(sports = it.sports.copy(sportsLeagues = null)) }
        assertNull("back to the country's leagues", store.settings.first().sports.sportsLeagues)
    }

    /** Discussion #184 (drnks1-rgb): the viewer's order of the leagues is kept, and Sports follows it; the rest come after. */
    @Test
    fun theLeaguesKeepTheViewersOrder() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-leagues-${System.nanoTime()}.preferences_pb"))
        store.update { it.copy(sports = it.sports.copy(sportsLeagues = setOf("soccer/eng.1", "basketball/nba", "hockey/nhl"), sportsLeagueOrder = listOf("hockey/nhl", "soccer/eng.1"))) }
        val s = store.settings.first()
        assertEquals(listOf("hockey/nhl", "soccer/eng.1"), s.sports.sportsLeagueOrder)
        assertEquals(listOf("hockey/nhl", "soccer/eng.1", "basketball/nba"), SportsScores.orderedLeagues(s, "US").map { it.id })
    }

    /** GitHub #197: keys sent from a phone replace the ones given, the Drive key included; empty fields leave the rest. */
    @Test
    fun keysFromAPhoneReplaceOnlyTheOnesGiven() {
        val before = AppSettings(tmdbKey = "old-tmdb", aiKey = "old-ai", syncDriveClientId = "old-id")
        val after = before.withPhoneKeys(mapOf("drive_id" to " new-id ", "drive_secret" to "new-secret", "tmdb" to "", "ai" to "new-ai", "trakt_id" to " own-trakt ", "simkl_id" to ""))
        assertEquals("own-trakt", after.watchSync.traktClientId)
        assertNull("an empty field leaves Tiviate's own", after.watchSync.simklClientId)
        assertEquals("new-id", after.syncDriveClientId)
        assertEquals("new-secret", after.syncDriveClientSecret)
        assertEquals("new-ai", after.aiKey)
        assertEquals("an empty field leaves the key", "old-tmdb", after.tmdbKey)
    }

    /** GitHub #198: the side menu's order and hidden entries, and the Back path, are kept; entries added later appear. */
    @Test
    fun theSideMenuAndTheBackPathPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-menu-${System.nanoTime()}.preferences_pb"))
        store.settings.first().let {
            assertEquals(DEFAULT_MENU_ENTRIES, it.menuEntries)
            assertTrue(it.hiddenMenuEntries.isEmpty())
            assertFalse(it.backThroughMenus)
        }
        val order = listOf("rail_tv", "rail_library", "rail_search", "rail_assistant", "rail_sports", "rail_radar", "rail_recordings")
        store.update { it.copy(menuEntries = order, hiddenMenuEntries = setOf("rail_assistant", "rail_recordings"), backThroughMenus = true) }
        store.settings.first().let {
            assertEquals(order, it.menuEntries)
            assertEquals(setOf("rail_assistant", "rail_recordings"), it.hiddenMenuEntries)
            assertTrue(it.backThroughMenus)
        }
        // An entry an update adds lands in its default place.
        assertEquals(listOf("rail_search", "rail_new", "rail_tv"), mergeCardOrder(listOf("rail_search", "rail_tv"), listOf("rail_search", "rail_new", "rail_tv")))
    }

    @Test
    fun failoverToOtherPlaylistsIsOnByDefaultAndPersists() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-fo-${System.nanoTime()}.preferences_pb"))
        assertTrue(store.settings.first().failoverToOtherPlaylists)
        store.update { it.copy(failoverToOtherPlaylists = false) }
        assertFalse(store.settings.first().failoverToOtherPlaylists)
    }

    @Test
    fun recentSearchesPutTheNewestFirstWithoutRepeats() {
        assertEquals(listOf("bbc"), rememberSearch(emptyList(), "  bbc "))
        assertEquals(listOf("BBC", "sky"), rememberSearch(listOf("sky", "bbc"), "BBC"))
        assertEquals(listOf("sky"), rememberSearch(listOf("sky"), "   "))
        val full = (1..MAX_RECENT_SEARCHES).map { "q$it" }
        assertEquals(listOf("new") + full.dropLast(1), rememberSearch(full, "new"))
    }

    @Test
    fun searchSettingsPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-search-${System.nanoTime()}.preferences_pb"))
        val defaults = store.settings.first()
        assertTrue("on since 0.7.7", defaults.searchFavoritesFirst)
        assertTrue(defaults.searchHistoryOn)
        assertTrue(defaults.guideDescriptions)
        assertFalse(defaults.preferSoftwareAudio)
        store.update { it.copy(searchFavoritesFirst = false, recentSearches = listOf("news", "sport"), guideDescriptions = false, preferSoftwareAudio = true) }
        val saved = store.settings.first()
        assertFalse(saved.searchFavoritesFirst)
        assertEquals(listOf("news", "sport"), saved.recentSearches)
        assertFalse(saved.guideDescriptions)
        assertTrue(saved.preferSoftwareAudio)
    }

    @Test
    fun watchedProgrammesKeepTheNewestOncePerShowing() = runBlocking {
        val news = WatchedProgramme(1_000, 2_000, 1, "bbc", "BBC One", "News")
        var history = rememberProgramme(emptyList(), news)
        history = rememberProgramme(history, WatchedProgramme(3_000, 4_000, 1, "sky", "Sky", "Football"))
        history = rememberProgramme(history, news) // watched again: moves to the top, not twice
        assertEquals(listOf("News", "Football"), history.mapNotNull(WatchedProgramme::decode).map { it.title })
        assertEquals(news, WatchedProgramme.decode(history.first()))
        val many = (1..40).fold(emptyList<String>()) { h, i -> rememberProgramme(h, news.copy(startMs = i.toLong())) }
        assertEquals(MAX_PROGRAMME_HISTORY, many.size)

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-programmes-${System.nanoTime()}.preferences_pb"))
        store.update { it.copy(programmeHistory = history) }
        assertEquals(history, store.settings.first().programmeHistory)
    }

    @Test
    fun subtitleOffsetsDefaultPersistAndFallbackToGlobal() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-sub-offset-${System.nanoTime()}.preferences_pb"))

        val d = store.settings.first()
        assertEquals(0, d.subtitleOffsetMs)
        assertEquals(emptyMap<String, Int>(), d.channelSubtitleOffsets)
        assertEquals(0, d.subtitleOffsetFor("1:x:9"))
        assertEquals(0, d.subtitleOffsetFor(null))
        assertFalse("subtitle_offset_ms syncs across devices", SettingsStore.syncLocal("subtitle_offset_ms"))
        assertFalse("channel_subtitle_offsets syncs across devices", SettingsStore.syncLocal("channel_subtitle_offsets"))

        val perChannel = mapOf(
            "1:x:9" to -1500,
            "2:http://host/live?id=42&sig=abc=" to 2500,
            "1:zero" to 0,
        )
        store.update { it.copy(subtitleOffsetMs = 400, channelSubtitleOffsets = perChannel) }
        val saved = store.settings.first()
        assertEquals(400, saved.subtitleOffsetMs)
        assertEquals(perChannel, saved.channelSubtitleOffsets)
        assertEquals("per-channel negative offset wins", -1500, saved.subtitleOffsetFor("1:x:9"))
        assertEquals("per-channel key containing = round-trips", 2500, saved.subtitleOffsetFor("2:http://host/live?id=42&sig=abc="))
        assertEquals("explicit 0 override beats non-zero global", 0, saved.subtitleOffsetFor("1:zero"))
        assertEquals("unconfigured channel falls back to global", 400, saved.subtitleOffsetFor("1:other"))
        assertEquals("null channel key falls back to global", 400, saved.subtitleOffsetFor(null))

        store.update { it.copy(subtitleOffsetMs = -300, channelSubtitleOffsets = emptyMap()) }
        val updated = store.settings.first()
        assertEquals(-300, updated.subtitleOffsetMs)
        assertEquals(emptyMap<String, Int>(), updated.channelSubtitleOffsets)
        assertEquals(-300, updated.subtitleOffsetFor("1:x:9"))
    }
}

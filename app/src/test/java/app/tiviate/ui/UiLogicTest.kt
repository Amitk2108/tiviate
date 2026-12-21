package app.tiviate.ui

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.components.KeyAction
import app.tiviate.ui.components.LongPressDetector
import app.tiviate.ui.components.OkPress
import app.tiviate.ui.components.logoCandidates
import app.tiviate.ui.components.logosToFetch
import app.tiviate.ui.components.monogramInitials
import app.tiviate.ui.player.optionOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UiLogicTest {

    private fun channel(logo: String?, fallback: String?) = ChannelEntity(
        playlistId = 1, stableKey = "k", number = 1, name = "N", groupName = null, logoUrl = logo, streamUrl = "s",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = fallback,
        catchupDays = null, sortIndex = 1, syncStamp = 1,
    )

    @Test
    fun focusedItemsKeepRoomAroundThem() {
        val f: (Float, Float, Float) -> Float = { o, s, c -> app.tiviate.ui.theme.comfortScroll(o, s, c) }
        assertEquals("inside the comfortable zone: no scroll", 0f, f(400f, 60f, 1000f), 0.01f)
        assertEquals("near the bottom: scroll down until a fifth is clear", 60f, f(800f, 60f, 1000f), 0.01f)
        assertEquals("near the top: scroll back up (the heading reappears)", -150f, f(50f, 60f, 1000f), 0.01f)
        assertEquals("taller than the zone: centred", 0f, f(100f, 800f, 1000f), 0.01f)
    }

    @Test
    fun minutesLeftRoundsUp() {
        val now = 1_000_000_000L
        assertEquals(34, app.tiviate.ui.components.minutesLeft(now + 33 * 60_000 + 1, now))
        assertEquals(1, app.tiviate.ui.components.minutesLeft(now + 5_000, now))
        assertEquals(0, app.tiviate.ui.components.minutesLeft(now - 5_000, now))
    }

    @Test
    fun backToLiveSitsRightAfterPause() {
        val order = listOf("option_guide", "option_playpause", "option_audio")
        val tags = listOf("option_audio", "option_live", "option_unknown", "option_playpause", "option_guide")
        assertEquals(
            listOf("option_guide", "option_playpause", "option_live", "option_audio", "option_unknown"),
            tags.sortedBy { optionOrder(order, it) },
        )
    }

    /** GitHub #48: a phone's Exit fullscreen card sits right after TV guide, whatever order was saved. */
    @Test
    fun exitFullscreenSitsRightAfterTheGuide() {
        val order = listOf("option_channels", "option_guide", "option_playpause")
        val tags = listOf("option_playpause", "option_exit_fullscreen", "option_guide", "option_channels")
        assertEquals(
            listOf("option_channels", "option_guide", "option_exit_fullscreen", "option_playpause"),
            tags.sortedBy { optionOrder(order, it) },
        )
    }

    /** GitHub #48 on TV: the options open with Channels, TV guide and Exit in view, while the focused card is on screen. */
    @Test
    fun theOptionsRowShowsItsFirstCardsOnTv() {
        val cards = app.tiviate.data.DEFAULT_OPTION_CARDS
        assertEquals(cards.indexOf("option_guide") + 1, cards.indexOf("option_exit"))
        assertEquals(0, app.tiviate.ui.player.firstCardShown(cards.indexOf("option_playpause")))
        assertEquals(0, app.tiviate.ui.player.firstCardShown(5))
        assertEquals(10, app.tiviate.ui.player.firstCardShown(12))
    }

    @Test
    fun logoModelFallsBackInOrder() {
        // Plain-http logos are tried over https first: some networks stall plain http to CDNs.
        assertEquals(
            listOf("https://a.png", "http://a.png", "https://b.png"),
            logoCandidates(channel("http://a.png", "https://b.png")),
        )
        assertEquals(listOf("https://b.png", "http://b.png"), logoCandidates(channel("  ", "http://b.png")))
        assertEquals(listOf("https://a.png", "http://a.png"), logoCandidates(channel("http://a.png", "http://a.png")))
        assertEquals(listOf("https://x/logo.svg"), logoCandidates(channel("https://x/logo.svg", null)))
        assertEquals(emptyList<String>(), logoCandidates(channel(null, null)))
    }

    @Test
    fun onlyLogosNotSavedYetAreFetched() {
        val channels = listOf(
            channel("https://a.png", null), channel("https://b.png", null),
            channel("https://a.png", null), // same logo twice: fetched once
            channel(null, null), // no logo
        )
        assertEquals(listOf("https://b.png"), logosToFetch(channels) { it == "https://a.png" })
        assertEquals(emptyList<String>(), logosToFetch(channels) { true }) // everything saved: nothing to do
    }

    @Test
    fun monogramInitials() {
        assertEquals("BO", monogramInitials("BBC One"))
        assertEquals("5", monogramInitials("5"))
        assertEquals("CO", monogramInitials("Colors"))
        assertEquals("SS", monogramInitials("Star Sports 1 HD"))
        assertEquals("?", monogramInitials("  "))
    }

    private fun down(t: Long, repeat: Int) = KeyEvent(0, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, repeat)
    private fun up(t: Long) = KeyEvent(0, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0)

    @Test
    fun longPressAfterThreshold() {
        val d = LongPressDetector(thresholdMs = 500)
        assertEquals(KeyAction.None, d.onKey(down(0, 0)))
        assertEquals(KeyAction.None, d.onKey(down(250, 1)))
        assertEquals(KeyAction.Long, d.onKey(down(520, 2)))
        assertEquals(KeyAction.None, d.onKey(down(600, 3)))
        assertEquals(KeyAction.None, d.onKey(up(700)))
    }

    /** Reddit report (screenshot): the Option cards list showed "option_record" and "option_multiview", untranslated. */
    @Test
    fun everyOptionCardHasAName() {
        val missing = app.tiviate.data.DEFAULT_OPTION_CARDS.filter { it !in app.tiviate.ui.organise.OPTION_CARD_TITLES }
        assertEquals(emptyList<String>(), missing)
    }

    /** Reddit report: a held OK opened the channel menu, and letting go picked its first item. */
    @Test
    fun okReleaseCountsOnlyOnTheCardThatSawThePress() {
        val held = OkPress(); val menuItem = OkPress(); var longs = 0
        assertFalse(held.consume(down(0, 0)) { longs++ })
        assertTrue(held.consume(down(500, 1)) { longs++ }) // the long press, once
        assertTrue(held.consume(down(550, 2)) { longs++ })
        assertEquals(1, longs)
        // The menu took focus: the rest of the hold and the release land on its first item and are dropped.
        assertTrue(menuItem.consume(down(600, 3), null))
        assertTrue(menuItem.consume(up(700), null))
        // Back on the held card later, a short press still clicks.
        assertFalse(held.consume(down(2_000, 0)) { longs++ })
        assertFalse(held.consume(up(2_100)) { longs++ })
        assertFalse(held.swallowClick)
        assertEquals(1, longs)
    }

    @Test
    fun theReleaseThatEndsALongPressIsNotAClick() {
        val card = OkPress()
        card.consume(down(0, 0)) {}
        card.consume(down(500, 1)) {}
        assertFalse(card.consume(up(600)) {}) // reaches the TV Surface (ends its pressed look)…
        assertTrue(card.swallowClick) // …but the click it reports is dropped
    }

    @Test
    fun shortPressOnRelease() {
        val d = LongPressDetector(thresholdMs = 500)
        assertEquals(KeyAction.None, d.onKey(down(0, 0)))
        assertEquals(KeyAction.Short, d.onKey(up(120)))
    }

    @Test
    fun favoritesOnlyAndPlaylistsThatAreOffShapeTheGroupLists() {
        val groups = listOf(app.tiviate.data.db.CategoryRow("News", 3))
        val on = app.tiviate.data.db.PlaylistEntity(id = 2, name = "Two", type = app.tiviate.data.db.PlaylistType.M3U_URL)
        val off = app.tiviate.data.db.PlaylistEntity(id = 3, name = "Three", type = app.tiviate.data.db.PlaylistType.M3U_URL, enabled = false)
        val active = app.tiviate.data.db.PlaylistEntity(id = 1, name = "One", type = app.tiviate.data.db.PlaylistType.M3U_URL)
        val playlists = listOf(active, on, off)

        val normal = app.tiviate.ui.guide.groupEntries(groups, playlists, activeId = 1)
        assertEquals(6, normal.count { it is app.tiviate.ui.guide.GroupEntry.Pick })
        assertEquals(listOf("Two"), normal.filterIsInstance<app.tiviate.ui.guide.GroupEntry.SwitchPlaylist>().map { it.playlist.name })
        // Two playlists are on, so "Favorites from all playlists" is offered; with one on, it isn't.
        assertTrue(normal.any { it is app.tiviate.ui.guide.GroupEntry.Pick && it.category == app.tiviate.data.Category.AllFavorites })
        val single = app.tiviate.ui.guide.groupEntries(groups, listOf(active, off), activeId = 1)
        assertFalse(single.any { it is app.tiviate.ui.guide.GroupEntry.Pick && it.category == app.tiviate.data.Category.AllFavorites })

        val favOnly = app.tiviate.ui.guide.groupEntries(groups, playlists, activeId = 1, showFavorites = false, favoritesOnly = true)
        assertEquals(listOf(app.tiviate.data.Category.Favorites, app.tiviate.data.Category.AllFavorites), favOnly.filterIsInstance<app.tiviate.ui.guide.GroupEntry.Pick>().map { it.category })

        val rail = app.tiviate.ui.player.railEntries(groups, playlists, activeId = 1, favoritesOnly = true)
        assertEquals(listOf(app.tiviate.data.Category.Favorites, app.tiviate.data.Category.AllFavorites), rail.filterIsInstance<app.tiviate.ui.player.RailEntry.Pick>().map { it.category })
        assertEquals(listOf("Two"), rail.filterIsInstance<app.tiviate.ui.player.RailEntry.SwitchPlaylist>().map { it.playlist.name })
    }

    /** GitHub #139: "All channels in all playlists" is offered when turned on and two playlists or more are on. */
    @Test
    fun allChannelsInAllPlaylistsIsOfferedWhenTurnedOn() {
        val groups = listOf(app.tiviate.data.db.CategoryRow("News", 3))
        val one = app.tiviate.data.db.PlaylistEntity(id = 1, name = "One", type = app.tiviate.data.db.PlaylistType.M3U_URL)
        val two = app.tiviate.data.db.PlaylistEntity(id = 2, name = "Two", type = app.tiviate.data.db.PlaylistType.M3U_URL)
        fun offered(entries: List<Any>) = entries.any {
            (it is app.tiviate.ui.guide.GroupEntry.Pick && it.category == app.tiviate.data.Category.AllChannels) ||
                (it is app.tiviate.ui.player.RailEntry.Pick && it.category == app.tiviate.data.Category.AllChannels)
        }
        assertFalse("off by default", offered(app.tiviate.ui.guide.groupEntries(groups, listOf(one, two), activeId = 1)))
        assertTrue(offered(app.tiviate.ui.guide.groupEntries(groups, listOf(one, two), activeId = 1, allPlaylistsChannels = true)))
        assertTrue(offered(app.tiviate.ui.player.railEntries(groups, listOf(one, two), activeId = 1, allPlaylistsChannels = true)))
        assertFalse("one playlist: nothing to join", offered(app.tiviate.ui.guide.groupEntries(groups, listOf(one), activeId = 1, allPlaylistsChannels = true)))
        assertTrue("under All playlists in sections", app.tiviate.ui.guide.isAllPlaylists(app.tiviate.data.Category.AllChannels))
    }

    /** Owner 11 Dec (LAUNCHdano, Reddit): "All playlists" first, then each playlist as a section, only the one in use open. */
    @Test
    fun severalPlaylistsShowAsSectionsWithOnlyTheActiveOneOpen() {
        val groups = listOf(app.tiviate.data.db.CategoryRow("News", 3))
        val zero = app.tiviate.data.db.PlaylistEntity(id = 4, name = "Zero", type = app.tiviate.data.db.PlaylistType.M3U_URL)
        val active = app.tiviate.data.db.PlaylistEntity(id = 1, name = "One", type = app.tiviate.data.db.PlaylistType.M3U_URL)
        val two = app.tiviate.data.db.PlaylistEntity(id = 2, name = "Two", type = app.tiviate.data.db.PlaylistType.M3U_URL)
        val off = app.tiviate.data.db.PlaylistEntity(id = 3, name = "Three", type = app.tiviate.data.db.PlaylistType.M3U_URL, enabled = false)
        val playlists = listOf(zero, active, two, off)
        fun describe(e: app.tiviate.ui.guide.GroupEntry) = when (e) {
            is app.tiviate.ui.guide.GroupEntry.Header -> "[" + (e.playlist?.name ?: "All") + "]"
            is app.tiviate.ui.guide.GroupEntry.Pick -> e.category.toString()
            is app.tiviate.ui.guide.GroupEntry.SwitchPlaylist -> ">" + e.playlist.name
        }
        val flat = app.tiviate.ui.guide.groupEntries(groups, playlists, activeId = 1)
        val tree = app.tiviate.ui.guide.groupTree(flat, playlists, activeId = 1)
        assertEquals(
            listOf("[All]", "AllFavorites", "AllRecent", ">Zero", "[One]", "Favorites", "All", "Recent", "Group(name=News)", ">Two"),
            tree.map(::describe),
        )
        // OK on the open playlist closes it: its groups go, the other playlists stay.
        assertEquals(listOf("[All]", "AllFavorites", "AllRecent", ">Zero", "[One]", ">Two"), app.tiviate.ui.guide.closeSection(tree).map(::describe))
        // One playlist: no sections.
        val single = app.tiviate.ui.guide.groupEntries(groups, listOf(active, off), activeId = 1)
        assertEquals(single, app.tiviate.ui.guide.groupTree(single, listOf(active, off), activeId = 1))

        // The player's list: Search first, Settings last, the same sections between.
        val rail = app.tiviate.ui.player.railTree(app.tiviate.ui.player.railEntries(groups, playlists, activeId = 1), playlists, activeId = 1)
        assertEquals(app.tiviate.ui.player.RailEntry.Search, rail.first())
        assertEquals(app.tiviate.ui.player.RailEntry.Settings, rail.last())
        assertEquals(listOf(null, 1L), rail.filterIsInstance<app.tiviate.ui.player.RailEntry.Header>().map { it.playlist?.id })
        assertEquals(listOf(4L, 2L), rail.filterIsInstance<app.tiviate.ui.player.RailEntry.SwitchPlaylist>().map { it.playlist.id })
        val closedRail = app.tiviate.ui.player.closeRailSection(rail)
        assertFalse("its groups close", closedRail.any { it is app.tiviate.ui.player.RailEntry.Pick && it.category == app.tiviate.data.Category.Group("News") })
        assertTrue("All playlists' stay", closedRail.any { it is app.tiviate.ui.player.RailEntry.Pick && it.category == app.tiviate.data.Category.AllRecent })
        assertEquals(app.tiviate.ui.player.RailEntry.Settings, closedRail.last())
    }

    @Test
    fun thePhoneGuideShowsTheChosenTimeAndTwiceThatOnWideScreens() {
        // GitHub #89 (trmdi): fewer minutes on screen make every programme's tile wider.
        assertEquals(60 * 60_000L, app.tiviate.ui.phone.phoneGuideWindowMs(minutes = 60, wide = false))
        assertEquals("as before by default", 90 * 60_000L, app.tiviate.ui.phone.phoneGuideWindowMs(minutes = 90, wide = false))
        assertEquals("as before by default", 180 * 60_000L, app.tiviate.ui.phone.phoneGuideWindowMs(minutes = 90, wide = true))
        assertEquals(listOf(90, 120, 180, 60), listOf(60, 90, 120, 180).map { app.tiviate.ui.phone.nextPhoneGuideMinutes(it) })
    }

    @Test
    fun theGuideHasItsOwnFontSizeOrTheApps() {
        // Reddit (dberthia): the guide's text size apart from the rest of the app.
        assertEquals(1.6f, app.tiviate.ui.guide.guideScale(app.tiviate.data.AppSettings(fontSize = app.tiviate.data.FontSize.MEDIUM, guideFontSize = app.tiviate.data.FontSize.LARGEST)), 0f)
        assertEquals("unset: the app's", 1.15f, app.tiviate.ui.guide.guideScale(app.tiviate.data.AppSettings(fontSize = app.tiviate.data.FontSize.LARGE)), 0f)
        val cycle = generateSequence(app.tiviate.ui.guide.nextGuideFontSize(null)) { app.tiviate.ui.guide.nextGuideFontSize(it) }.take(6).toList()
        assertEquals(app.tiviate.data.FontSize.entries.toList(), cycle)
        assertEquals("after the largest: the app's again", null, app.tiviate.ui.guide.nextGuideFontSize(app.tiviate.data.FontSize.LARGEST))
    }

    @Test
    fun withAutoSwitchTheReminderWaitsForTheStartThenSwitches() {
        // GitHub #94: (how long the prompt stays, whether it then switches to the channel)
        assertEquals(90_000L to true, app.tiviate.ui.components.reminderEnd(autoSwitch = true, leftMs = 90_000))
        assertEquals("already started", 0L to true, app.tiviate.ui.components.reminderEnd(autoSwitch = true, leftMs = -5_000))
        assertEquals("as before: a minute, then it goes", 60_000L to false, app.tiviate.ui.components.reminderEnd(autoSwitch = false, leftMs = 90_000))
    }

    @Test
    fun reminderCountdownShowsMinutesAndSecondsUntilTheStart() {
        assertEquals("5:00", app.tiviate.ui.components.reminderCountdown(300_000))
        assertEquals("0:01", app.tiviate.ui.components.reminderCountdown(1))
        assertEquals("1:05", app.tiviate.ui.components.reminderCountdown(64_200))
        assertEquals(null, app.tiviate.ui.components.reminderCountdown(0))
    }

    @Test
    fun guideLogosCanComeFirst() {
        val c = channel("https://playlist/a.png", "https://guide/b.png")
        assertEquals(listOf("https://playlist/a.png", "https://guide/b.png"), logoCandidates(c, guideFirst = false))
        assertEquals(listOf("https://guide/b.png", "https://playlist/a.png"), logoCandidates(c, guideFirst = true))
        assertEquals(listOf("https://playlist/a.png"), logoCandidates(channel("https://playlist/a.png", null), guideFirst = true))
    }

    @Test
    fun aPictureNamedLikeTheChannelComesFirst() {
        val pictures = app.tiviate.ui.components.LocalLogos.pictures(
            listOf("BBC One.png" to "content://f/1", "notes.txt" to "content://f/2", "sky-news.JPG" to "content://f/3"),
        )
        assertEquals(mapOf("bbcone" to "content://f/1", "skynews" to "content://f/3"), pictures)
        val bbc = channel("https://playlist/a.png", null).copy(name = "BBC  ONE")
        assertEquals(listOf("content://f/1", "https://playlist/a.png"), logoCandidates(bbc, guideFirst = false, local = pictures))
        assertEquals(listOf("https://playlist/a.png"), logoCandidates(bbc.copy(name = "ITV"), guideFirst = false, local = pictures))
    }
}

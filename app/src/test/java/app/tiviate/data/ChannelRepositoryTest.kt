package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.xmltv.XmltvProgramme
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.GroupPrefEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChannelRepositoryTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()
    private val repo = ChannelRepository(db, clock = { 1_000L })

    @After
    fun tearDown() = db.close()

    private suspend fun seed(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf("A" to "News", "B" to "Sports", "C" to "News", "D" to "News").mapIndexed { i, (n, g) ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = g, logoUrl = null, streamUrl = "s$n",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = "1:$n", logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        return pid
    }

    /**
     * Reports 441 and 480 (damian3381): a channel is found however its name is spaced: "Sportklub" finds "Sport Klub",
     * "Sport Klub" finds "SportKlub" though "Sport Klub" names were found too, "USANetwork" finds "USA Network".
     */
    @Test
    fun namesAreFoundWithOrWithoutTheirSpaces() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf("Sport Klub 1 HD", "SportKlub 2", "USA Network", "Cobalt Movies").mapIndexed { i, n ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$i",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        fun names(q: String) = runBlocking { repo.searchChannels(pid, q) }.map { it.name }.sorted()
        assertEquals(listOf("Sport Klub 1 HD", "SportKlub 2"), names("Sportklub"))
        assertEquals(listOf("Sport Klub 1 HD", "SportKlub 2"), names("Sport Klub"))
        assertEquals(listOf("USA Network"), names("USANetwork"))
        assertEquals(listOf("USA Network"), names("USA Network"))
        assertEquals(listOf("Cobalt Movies"), names("cobalt"))
        assertEquals(emptyList<String>(), names("Ember"))
    }

    /** Report 445: a typed number picks its place in the group, reading only up to it; out of range is no channel. */
    @Test
    fun aNumberPicksItsPlaceInTheGroup() = runBlocking {
        val pid = seed()
        assertEquals("C", repo.channelAt(pid, Category.All, 3)?.name)
        assertEquals("C", repo.channelAt(pid, Category.Group("News"), 2)?.name)
        assertEquals(null, repo.channelAt(pid, Category.All, 5))
        assertEquals(null, repo.channelAt(pid, Category.All, 0))
    }

    /** Reddit: an empty Catch-up group kept the remote stuck; it comes back at start only when a channel has an archive. */
    @Test
    fun aSavedCatchupGroupComesBackOnlyWithAnArchive() = runBlocking {
        val pid = seed()
        val saved = Category.remember(Category.CatchUp)
        assertEquals(Category.All, repo.restoreGroup(pid, saved))
        assertFalse(db.channels().hasCatchup(pid).first())
        assertEquals(Category.Group("News"), repo.restoreGroup(pid, Category.remember(Category.Group("News"))))
        db.channels().insertAll(
            listOf(
                ChannelEntity(
                    playlistId = pid, stableKey = "E", number = 5, name = "E", groupName = "News", logoUrl = null, streamUrl = "sE",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = "1:E", logoFallback = null,
                    catchupDays = 3, sortIndex = 5, syncStamp = 1,
                ),
            ),
        )
        assertTrue(db.channels().hasCatchup(pid).first())
        assertEquals(Category.CatchUp, repo.restoreGroup(pid, saved))
    }

    @Test
    fun neighborWrapsWithinGroup() = runBlocking {
        val pid = seed()
        val d = db.channels().byKey(pid, "D")!!
        val a = db.channels().byKey(pid, "A")!!
        assertEquals("A", repo.neighbor(pid, Category.Group("News"), d, forward = true)?.name)
        assertEquals("D", repo.neighbor(pid, Category.Group("News"), a, forward = false)?.name)
        assertEquals("B", repo.neighbor(pid, Category.All, a, forward = true)?.name)
    }

    /** Reddit (r/Tiviate): favourites sorted by name or number (Settings), and numbered from 1 for the number keys. */
    @Test
    fun favoritesSortAndNumberFromOne() = runBlocking {
        val sort = kotlinx.coroutines.flow.MutableStateFlow(ChannelSort.MANUAL)
        val favRepo = ChannelRepository(db, clock = { 1_000L }, favoritesSort = sort)
        val pid = seed()
        db.favorites().toggle(pid, "D", nowMs = 1)
        db.favorites().toggle(pid, "B", nowMs = 2)
        db.favorites().toggle(pid, "C", nowMs = 3)
        assertEquals("my order: as added", listOf("D", "B", "C"), favRepo.list(pid, Category.Favorites).map { it.name })
        sort.value = ChannelSort.NAME
        assertEquals(listOf("B", "C", "D"), favRepo.list(pid, Category.Favorites).map { it.name })
        assertEquals("the 2nd favourite in that order", "C", favRepo.favoriteAt(pid, 2)?.name)
        assertEquals(null, favRepo.favoriteAt(pid, 4))
        assertEquals("the channels' own sort is untouched", listOf("A", "B", "C", "D"), favRepo.list(pid, Category.All).map { it.name })
    }

    /** GitHub discussion #56: "Number every group 1, 2, 3…": a group counts from 1, and a number picks that place. */
    @Test
    fun everyGroupCanCountFromOne() = runBlocking {
        val pid = seed()
        assertTrue(numbersFromOne(Category.Group("News"), eachGroup = true, favorites = false))
        assertTrue("favourites alone, as before", numbersFromOne(Category.Favorites, eachGroup = false, favorites = true))
        assertFalse(numbersFromOne(Category.Group("News"), eachGroup = false, favorites = true))
        assertFalse("All channels keeps the playlist's numbers", numbersFromOne(Category.All, eachGroup = true, favorites = true))
        assertEquals("the 2nd channel of News", "C", repo.channelAt(pid, Category.Group("News"), 2)?.name)
        assertEquals(null, repo.channelAt(pid, Category.Group("News"), 4))
        val c = repo.channelAt(pid, Category.Group("News"), 2)!!
        assertEquals("C is 2nd in News", 2, repo.placeOf(pid, Category.Group("News"), c))
        assertEquals("and not in Sports", null, repo.placeOf(pid, Category.Group("Sports"), c))
    }

    @Test
    fun neighborInFavoritesFollowsFavoriteOrder() = runBlocking {
        val pid = seed()
        db.favorites().toggle(pid, "D", nowMs = 1)
        db.favorites().toggle(pid, "B", nowMs = 2)
        val d = db.channels().byKey(pid, "D")!!
        val b = db.channels().byKey(pid, "B")!!
        assertEquals("B", repo.neighbor(pid, Category.Favorites, d, forward = true)?.name)
        assertEquals("D", repo.neighbor(pid, Category.Favorites, b, forward = true)?.name)
    }

    @Test
    fun neighborInRecentGoesBackInTime() = runBlocking {
        val pid = seed()
        db.history().record(pid, "A", nowMs = 1, watchedSec = 5)
        db.history().record(pid, "C", nowMs = 2, watchedSec = 5)
        val c = db.channels().byKey(pid, "C")!!
        assertEquals("A", repo.neighbor(pid, Category.Recent, c, forward = true)?.name)
    }

    @Test
    fun currentNotInCategoryStartsAtFirst() = runBlocking {
        val pid = seed()
        val b = db.channels().byKey(pid, "B")!!
        assertEquals("A", repo.neighbor(pid, Category.Group("News"), b, forward = true)?.name)
    }

    @Test
    fun nowNextReturnsTwoPerChannel() = runBlocking {
        val pid = seed()
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        db.epg().insertProgrammes(
            listOf(
                ProgrammeEntity(sourceId = src, epgRef = "$src:x", startMs = 0, stopMs = 900, title = "Past", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:x", startMs = 900, stopMs = 2_000, title = "Now", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:x", startMs = 2_000, stopMs = 3_000, title = "Next", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:x", startMs = 3_000, stopMs = 4_000, title = "Later", generation = 0),
            ),
        )
        val nn = repo.nowNext(listOf("$src:x"))
        assertEquals("Now", nn.getValue("$src:x").now?.title)
        assertEquals("Next", nn.getValue("$src:x").next?.title)
    }

    /** Reddit (ex58): Guide time in minutes moves one guide channel's programmes, its on-now with them, and tells the screens. */
    @Test
    fun guideTimeInMinutesMovesOnNowAndTheGuideVersion() = runBlocking {
        val min = 60_000L
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        // The clock is 1 000 ms: "Early" is on now as the guide says; 5 minutes later, "Earlier" is.
        db.epg().insertProgrammes(
            listOf(
                ProgrammeEntity(sourceId = src, epgRef = "$src:x", startMs = -10 * min, stopMs = -4 * min, title = "Earlier", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:x", startMs = -4 * min, stopMs = 20 * min, title = "Early", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:y", startMs = -4 * min, stopMs = 20 * min, title = "Other", generation = 0),
            ),
        )
        assertEquals("Early", repo.nowNext(listOf("$src:x")).getValue("$src:x").now?.title)
        val before = repo.guideVersion().first()

        repo.shiftGuide("$src:x", 0, 5)

        assertEquals("Earlier", repo.nowNext(listOf("$src:x")).getValue("$src:x").now?.title)
        assertEquals(-5 * min, repo.programmes(listOf("$src:x"), -5 * min, 0).getValue("$src:x").first().startMs)
        assertEquals("another guide channel stays", -4 * min, repo.programmes(listOf("$src:y"), 0, 1).getValue("$src:y").single().startMs)
        assertNotEquals(before, repo.guideVersion().first())
        val after = repo.guideVersion().first()
        repo.shiftGuide("$src:x", 5, 5)
        assertEquals("no change, no reload", after, repo.guideVersion().first())
    }

    @Test
    fun positionOfCountsWithinCategory() = runBlocking {
        val pid = seed()
        val d = db.channels().byKey(pid, "D")!!
        assertEquals(3, repo.positionOf(pid, Category.All, d))
        assertEquals(2, repo.positionOf(pid, Category.Group("News"), d))
    }

    @Test
    fun ftsQueryUsesPrefixTokens() {
        assertEquals("star* sp*", ChannelRepository.ftsQuery("Star  Sp!"))
        assertEquals(null, ChannelRepository.ftsQuery("  ** "))
    }

    @Test
    fun searchFindsChannelsAndProgrammesOnNowWithTheirChannel() = runBlocking {
        val pid = seed()
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        // seed() links channel "C" to guide ref "1:C"; use the real source id for the programme.
        db.channels().setEpg(db.channels().byKey(pid, "C")!!.id, "$src:C", null)
        db.epg().insertProgrammes(
            listOf(
                ProgrammeEntity(sourceId = src, epgRef = "$src:C", startMs = 500, stopMs = 2_000, title = "Cricket Live", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:C", startMs = 20_000_000, stopMs = 21_000_000, title = "Cricket Tomorrow", generation = 0),
            ),
        )
        val result = repo.search(pid, "cri")
        assertEquals(listOf("Cricket Live"), result.programmes.map { it.programme.title })
        assertEquals("C", result.programmes.single().channel.name)
        assertEquals(emptyList<String>(), result.channels.map { it.name })
        assertEquals(listOf("A"), repo.search(pid, "a").channels.map { it.name })
    }

    /** Reddit (n8th8n): search looks in the other enabled playlists too, after the one in use. */
    @Test
    fun searchAlsoLooksInTheOtherPlaylists() = runBlocking {
        fun channels(pid: Long, vararg names: String) = names.mapIndexed { i, n ->
            ChannelEntity(
                playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$pid-$i",
                tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                catchupDays = null, sortIndex = i + 1, syncStamp = 1,
            )
        }
        val home = db.playlists().insert(PlaylistEntity(name = "Home", type = PlaylistType.M3U_URL, url = "u1", sortIndex = 0))
        val sport = db.playlists().insert(PlaylistEntity(name = "Sport", type = PlaylistType.M3U_URL, url = "u2", sortIndex = 1))
        db.channels().insertAll(channels(sport, "Sky Sports", "Arena") + channels(home, "Sky News", "Kids"))
        assertEquals(listOf("Sky News"), repo.search(home, "sky").channels.map { it.name })
        assertEquals(listOf("Sky News", "Sky Sports"), repo.search(home, "sky", others = listOf(sport)).channels.map { it.name })
    }

    /** GitHub #32: Cyrillic and accented names are found whatever the case typed (SQLite's simple tokenizer folds ASCII only). */
    @Test
    fun searchFindsNamesOutsideAsciiWhateverTheCase() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf("Первый канал", "НТВ HD", "Markíza").mapIndexed { i, n ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$i",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        assertEquals(listOf("Первый канал"), repo.search(pid, "перв").channels.map { it.name })
        assertEquals(listOf("НТВ HD"), repo.search(pid, "нтв").channels.map { it.name })
        assertEquals(listOf("Markíza"), repo.search(pid, "markiza").channels.map { it.name })
    }

    /** Discussion #141 (AlexYangYH): Chinese names run words together, so "新闻" must be found inside "综合新闻" and "ABC新闻" too. */
    @Test
    fun chineseWordsAreFoundInsideANameNotOnlyAtItsStart() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf("新闻综合", "ABC 新闻", "综合新闻", "ABC新闻", "体育").mapIndexed { i, n ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$i",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        assertEquals(listOf("新闻综合", "ABC 新闻", "综合新闻", "ABC新闻"), repo.search(pid, "新闻").channels.map { it.name })
        assertEquals(listOf("ABC 新闻", "ABC新闻"), repo.search(pid, "abc 新闻").channels.map { it.name })
        assertEquals("other scripts still match word starts", null, ChannelRepository.containsPattern("sky news"))
    }

    /** GitHub #52 (after #46): a TV found nothing for "ТНТ" although the channel was there. A search index out of step mends itself. */
    @Test
    fun aSearchIndexOutOfStepIsRebuilt() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf("ТНТ HD", "ТНТ4", "Первый канал").mapIndexed { i, n ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$i",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        db.openHelper.writableDatabase.execSQL("DELETE FROM channel_fts WHERE docid IN (SELECT id FROM channel)") // the index loses its entries
        assertEquals(listOf("ТНТ HD", "ТНТ4"), repo.search(pid, "тнт").channels.map { it.name })
        assertEquals("nothing is made up", emptyList<String>(), repo.search(pid, "zzz").channels.map { it.name })
        assertEquals("the index works again", listOf("Первый канал"), db.channels().search(pid, "перв*").map { it.name })
    }

    /** GitHub #52 (SpainBoys): the channels showed only after the guide search, 15 s on a big guide; they come first now. */
    @Test
    fun channelsAreFoundOnTheirOwnBeforeTheGuideIsSearched() = runBlocking {
        val pid = seed()
        assertEquals(repo.search(pid, "a").channels.map { it.name }, repo.searchChannels(pid, "a").map { it.name })
        assertEquals(emptyList<String>(), repo.searchChannels(pid, " ").map { it.name })
    }

    /** A title on every hour: the archive lists the latest airings (it took the oldest of the week, then dropped them). */
    @Test
    fun theArchiveListsTheLatestAiringsOfACommonTitle() = runBlocking {
        val hour = 3_600_000L
        val now = 1_000 * hour
        val repoAt = ChannelRepository(db, clock = { now })
        val pid = seed()
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        val c = db.channels().byKey(pid, "C")!!
        db.channels().updateAllBlocking(listOf(c.copy(epgRef = "$src:C", catchupType = "xc", catchupDays = 7)))
        db.epg().insertProgrammes((1..150).map { n -> ProgrammeEntity(sourceId = src, epgRef = "$src:C", startMs = now - n * hour, stopMs = now - n * hour + hour, title = "News $n h ago", generation = 0) })
        val archive = repoAt.search(pid, "news").archive.map { it.programme.title }
        assertEquals("News 1 h ago", archive.first())
        assertEquals(40, archive.size)
    }

    @Test
    fun searchListsLaterProgrammesAndOnesStillInTheArchive() = runBlocking {
        val day = 86_400_000L
        val now = 10 * day
        val repoAt = ChannelRepository(db, clock = { now })
        val pid = seed()
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        val c = db.channels().byKey(pid, "C")!!
        // Channel C keeps a 2-day archive.
        db.channels().updateAllBlocking(listOf(c.copy(epgRef = "$src:C", catchupType = "xc", catchupDays = 2)))
        fun hour(start: Long, title: String) = ProgrammeEntity(sourceId = src, epgRef = "$src:C", startMs = start, stopMs = start + 3_600_000, title = title, generation = 0)
        db.epg().insertProgrammes(
            listOf(
                hour(now - 3 * day, "Cricket Old"), // older than the archive
                hour(now - day, "Cricket Yesterday"),
                hour(now + 4 * 3_600_000, "Cricket Tonight"),
                hour(now + 8 * day, "Cricket Next Week"), // more than a week away
            ),
        )
        val result = repoAt.search(pid, "cricket")
        assertEquals(emptyList<String>(), result.programmes.map { it.programme.title })
        assertEquals(listOf("Cricket Tonight"), result.later.map { it.programme.title })
        assertEquals(listOf("Cricket Yesterday"), result.archive.map { it.programme.title })
        // A hidden channel's programmes are left out.
        db.channels().updateAllBlocking(listOf(db.channels().byKey(pid, "C")!!.copy(hidden = true)))
        assertEquals(emptyList<String>(), repoAt.search(pid, "cricket").later.map { it.programme.title })
    }

    /** Discussion #176: with "Also search descriptions" on, a word in a programme's description finds it too, after title matches. */
    @Test
    fun searchCanLookInDescriptions() = runBlocking {
        val now = 10 * 86_400_000L
        val repoAt = ChannelRepository(db, clock = { now })
        val pid = seed()
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        val c = db.channels().byKey(pid, "C")!!
        db.channels().updateAllBlocking(listOf(c.copy(epgRef = "$src:C")))
        fun hour(start: Long, title: String, description: String?) =
            ProgrammeEntity(sourceId = src, epgRef = "$src:C", startMs = start, stopMs = start + 3_600_000, title = title, description = description, generation = 0)
        db.epg().insertProgrammes(
            listOf(hour(now + 3_600_000, "Evening Film", "With Tom Hanks as a pilot"), hour(now + 7_200_000, "Hanks Special", null)),
        )
        // Both start within three hours: the "on now and soon" part, in time order.
        assertEquals("titles only by default", listOf("Hanks Special"), repoAt.search(pid, "hanks").programmes.map { it.programme.title })
        assertEquals(listOf("Evening Film", "Hanks Special"), repoAt.search(pid, "hanks", details = true).programmes.map { it.programme.title })
        assertEquals("two letters: titles only", emptyList<String>(), repoAt.search(pid, "pi", details = true).programmes.map { it.programme.title })
    }

    @Test
    fun aGuideTimeOffsetMovesItsProgrammesAtOnce() = runBlocking {
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        db.epg().insertProgrammes(listOf(ProgrammeEntity(sourceId = src, epgRef = "$src:x", startMs = 3_600_000, stopMs = 7_200_000, title = "Show", generation = 0)))
        repo.setEpgOffset(src, 60)
        repo.setEpgOffset(src, 30) // half an hour back again: +30 min in all
        val p = db.epg().programmesFor(listOf("$src:x"), 0, Long.MAX_VALUE).single()
        assertEquals(3_600_000 + 1_800_000L, p.startMs)
        assertEquals(7_200_000 + 1_800_000L, p.stopMs)
        assertEquals(30, db.epg().source(src)!!.timeOffsetMin)
    }

    private fun prog(start: Long, stop: Long, title: String) =
        ProgrammeEntity(sourceId = 1, epgRef = "1:x", startMs = start, stopMs = stop, title = title, generation = 0)

    @Test
    fun nowNextGoesStaleWhenTheProgrammeOnAirEnds() {
        val entry = NowNext(prog(900, 2_000, "Now"), prog(2_000, 3_000, "Next"))
        assertFalse(entry.isStaleAt(1_999))
        assertTrue(entry.isStaleAt(2_000))
        val gap = NowNext(null, prog(5_000, 6_000, "Later"))
        assertFalse(gap.isStaleAt(4_999))
        assertTrue("the next programme has started", gap.isStaleAt(5_000))
        assertFalse("nothing known: refreshed when the guide updates instead", NowNext(null, null).isStaleAt(Long.MAX_VALUE))
    }

    @Test
    fun guideVersionChangesWhenARefreshSwapsInNewProgrammes() = runBlocking {
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        val before = repo.guideVersion().first()
        db.epg().swapGeneration(src, 1)
        assertNotEquals(before, repo.guideVersion().first())
    }

    // ---------------------------------------------------------------- sports on now

    private val hour = 3_600_000L
    private val at = 10 * 86_400_000L
    private var time = at
    private val sports = ChannelRepository(db, clock = { time })

    private suspend fun sportsPlaylist(): Pair<Long, Long> =
        db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u")) to
            db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))

    private fun sportsChannel(pid: Long, name: String, ref: String, group: String = "Sports", sort: Int = 1, hidden: Boolean = false) = ChannelEntity(
        playlistId = pid, stableKey = name, number = sort, name = name, groupName = group, logoUrl = null, streamUrl = "s$name",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = ref, logoFallback = null,
        catchupDays = null, sortIndex = sort, syncStamp = 1, hidden = hidden,
    )

    /** Two hours from [start] (by default one hour ago: on now). */
    private fun game(ref: String, title: String, start: Long = at - hour, category: String? = null) = ProgrammeEntity(
        sourceId = ref.substringBefore(':').toLong(), epgRef = ref, startMs = start, stopMs = start + 2 * hour, title = title,
        category = category, generation = 0,
    )

    @Test
    fun oneGameOnTwoChannelsIsOneGameWithTwoChoicesFavouriteFirst() = runBlocking {
        val (pid, src) = sportsPlaylist()
        db.channels().insertAll(
            listOf(
                sportsChannel(pid, "Sky Sports Main Event", "$src:main", sort = 1),
                sportsChannel(pid, "Sky Sports Main Event HD", "$src:main", sort = 2), // the same guide channel: one choice
                sportsChannel(pid, "Sky Sports Premier League", "$src:pl", sort = 3),
            ),
        )
        db.favorites().toggle(pid, "Sky Sports Premier League", nowMs = 1)
        db.epg().insertProgrammes(listOf(game("$src:main", "Arsenal v Chelsea"), game("$src:pl", "Arsenal v Chelsea", category = "Football")))
        val found = sports.sports(pid)
        assertEquals(listOf("Sky Sports Premier League", "Sky Sports Main Event"), found.onNow.single().channels.map { it.name })
        assertEquals(emptyList<SportsGame>(), found.later)
    }

    /** A user: Sports and Radar "always load". Loaded in the background, they show at once and keep up with the clock. */
    @Test
    fun sportsAndRadarLoadedInTheBackgroundShowAtOnce() = runBlocking {
        val (pid, src) = sportsPlaylist()
        db.channels().insertAll(
            listOf(sportsChannel(pid, "Film One", "$src:a", group = "Films", sort = 1), sportsChannel(pid, "News 24", "$src:b", group = "News", sort = 2)),
        )
        db.epg().insertProgrammes(
            listOf(game("$src:a", "The Heist", start = at - 10 * 60_000L, category = "Movie"), game("$src:b", "Evening News", start = at + 2 * 60_000L, category = "News")),
        )
        var now = at
        val repo = ChannelRepository(db, clock = { now })
        org.junit.Assert.assertNull("nothing before the first load", repo.radarPeek(pid))
        repo.warmSportsAndRadar(pid, sports = true, radar = true)
        assertEquals(listOf("Evening News"), repo.radarPeek(pid)!!.soon.map { it.programme.title })
        org.junit.Assert.assertNotNull(repo.sportsPeek(pid))
        now += 3 * 60_000L // the news has started meanwhile: what was kept is sorted again, without the database
        assertEquals(listOf("Evening News", "The Heist"), repo.radarPeek(pid)!!.started.map { it.programme.title })
        assertEquals(listOf("Evening News", "The Heist"), repo.radar(pid).started.map { it.programme.title })
        now += 11 * 60_000L
        org.junit.Assert.assertNull("too old to show", repo.radarPeek(pid))
        org.junit.Assert.assertNull(repo.sportsPeek(pid))
    }

    /** GitHub #77 Radar: what started in the last half hour and what starts in the next two, of one kind or all. */
    @Test
    fun radarListsWhatJustStartedAndWhatStartsSoonByKind() = runBlocking {
        val (pid, src) = sportsPlaylist()
        db.channels().insertAll(
            listOf(
                sportsChannel(pid, "Film One", "$src:a", group = "Films", sort = 1),
                sportsChannel(pid, "News 24", "$src:b", group = "News", sort = 2),
                sportsChannel(pid, "Kids Club", "$src:c", group = "Kids", sort = 3),
                sportsChannel(pid, "Secret", "$src:d", group = "Films", sort = 4, hidden = true),
            ),
        )
        db.epg().insertProgrammes(
            listOf(
                game("$src:a", "The Heist", start = at - 10 * 60_000L, category = "Movie"),
                game("$src:a", "Old Film", start = at - 2 * hour, category = "Movie"), // started long ago
                game("$src:b", "Evening News", start = at + 30 * 60_000L, category = "News"),
                game("$src:c", "Cartoon Time", start = at + 3 * hour, category = "Kids"), // too far off
                game("$src:d", "Hidden Film", start = at - 5 * 60_000L, category = "Movie"),
            ),
        )
        fun titles(r: RadarNow) = r.started.map { it.programme.title } to r.soon.map { it.programme.title }
        assertEquals(listOf("The Heist") to listOf("Evening News"), titles(sports.radar(pid, null)))
        assertEquals(listOf("The Heist") to emptyList<String>(), titles(sports.radar(pid, app.tiviate.core.match.ProgrammeKind.MOVIES)))
        assertEquals(emptyList<String>() to listOf("Evening News"), titles(sports.radar(pid, app.tiviate.core.match.ProgrammeKind.NEWS)))
        assertEquals("Film One", sports.radar(pid, null).started.single().channel.name)
        // Every kind at once, picked on the screen without asking again; the counts are what each kind shows.
        val all = sports.radar(pid)
        assertEquals(titles(sports.radar(pid, app.tiviate.core.match.ProgrammeKind.MOVIES)), titles(all.of(app.tiviate.core.match.ProgrammeKind.MOVIES)))
        assertEquals(2, all.count(null))
        assertEquals(1, all.count(app.tiviate.core.match.ProgrammeKind.NEWS))
        assertEquals(0, all.count(app.tiviate.core.match.ProgrammeKind.SPORTS))
    }

    /** Reddit (flchamp89): the provider's event channels, carrying a game in their name and no guide, are in Sports too. */
    @Test
    fun eventChannelsWithAGameInTheirNameAreSportsEvents() = runBlocking {
        val (pid, _) = sportsPlaylist()
        db.channels().insertAll(
            listOf(
                sportsChannel(pid, "PPV 1: UFC 300 Pereira v Hill", "x1", group = "USA | PPV", sort = 1),
                sportsChannel(pid, "PPV 2", "x2", group = "USA | PPV", sort = 2), // idle
                sportsChannel(pid, "Event 3 - NO EVENT", "x3", group = "Live Events", sort = 3),
                sportsChannel(pid, "NBA 01 | Lakers vs Celtics 19:30", "x4", group = "Live Events", sort = 4),
                sportsChannel(pid, "NBA 02 | Knicks vs Heat 20:00", "x5", group = "Live Events", sort = 5, hidden = true),
                sportsChannel(pid, "Bulls vs Nets", "x6", group = "Sports", sort = 6), // not an event group
            ),
        )
        assertEquals(listOf("PPV 1: UFC 300 Pereira v Hill", "NBA 01 | Lakers vs Celtics 19:30"), sports.sports(pid).events.map { it.name })
    }

    @Test
    fun hiddenChannelsAndChannelsInHiddenGroupsStayOutOfSportsAndSearch() = runBlocking {
        val (pid, src) = sportsPlaylist()
        db.channels().insertAll(
            listOf(
                sportsChannel(pid, "Alpha Sports", "$src:a", sort = 1),
                sportsChannel(pid, "Bravo Sports", "$src:b", sort = 2, hidden = true),
                sportsChannel(pid, "Charlie Sports", "$src:c", group = "Hidden Sports", sort = 3),
            ),
        )
        sports.setGroupHidden(pid, "Hidden Sports", true)
        db.epg().insertProgrammes(listOf("a", "b", "c").map { game("$src:$it", "Lakers at Celtics") })
        assertEquals(listOf("Alpha Sports"), sports.sports(pid).onNow.single().channels.map { it.name })
        assertEquals(listOf("Alpha Sports"), sports.search(pid, "Lakers").programmes.map { it.channel.name })
        assertEquals(emptyList<String>(), sports.search(pid, "Charlie").channels.map { it.name })
    }

    @Test
    fun aGameInFourHoursIsForLaterAndOneThatEndedIsGone() = runBlocking {
        val (pid, src) = sportsPlaylist()
        db.channels().insertAll(listOf(sportsChannel(pid, "Delta Sports", "$src:d")))
        db.epg().insertProgrammes(
            listOf(
                game("$src:d", "Inter - Milan", start = at + 4 * hour),
                game("$src:d", "Roma - Lazio", start = at - 3 * hour), // ended an hour ago
                game("$src:d", "Napoli - Juventus", start = at + 13 * hour), // after the next 12 hours
                game("$src:d", "Formula 1: Qualifying", start = at + 2 * hour), // a league, no category
                game("$src:d", "Darts", start = at + 4 * hour, category = "Sports"), // at the same time as a game: after it
            ),
        )
        val found = sports.sports(pid)
        assertEquals(emptyList<SportsGame>(), found.onNow)
        assertEquals("in time order", listOf("Formula 1: Qualifying", "Inter - Milan", "Darts"), found.later.map { it.programme.title })
    }

    @Test
    fun anotherPlaylistsChannelsNeverAppear() = runBlocking {
        val (pid, src) = sportsPlaylist()
        val other = db.playlists().insert(PlaylistEntity(name = "Other", type = PlaylistType.M3U_URL, url = "o"))
        db.channels().insertAll(
            listOf(
                sportsChannel(pid, "Alpha Sports", "$src:a"),
                sportsChannel(other, "Other Alpha Sports", "$src:a"), // the same guide channel in the other playlist
                sportsChannel(other, "Other Sports", "$src:o"),
            ),
        )
        db.epg().insertProgrammes(listOf(game("$src:a", "Lakers at Celtics"), game("$src:o", "Bulls at Knicks")))
        val game = sports.sports(pid).onNow.single()
        assertEquals("Lakers at Celtics", game.programme.title)
        assertEquals(listOf("Alpha Sports"), game.channels.map { it.name })
    }

    @Test
    fun aFilmIsNotListed() = runBlocking {
        val (pid, src) = sportsPlaylist()
        db.channels().insertAll(listOf(sportsChannel(pid, "Alpha Sports", "$src:a"), sportsChannel(pid, "Cobalt Movies", "$src:m", group = "Entertainment", sort = 2)))
        db.epg().insertProgrammes(
            listOf(
                game("$src:a", "Kramer vs. Kramer", category = "Movie"),
                game("$src:m", "Arsenal v Chelsea"), // no sport category, and not a sports channel
                game("$src:a", "Golf", start = at + hour, category = "Sports${XmltvProgramme.CATEGORY_SEPARATOR}Golf"),
            ),
        )
        val found = sports.sports(pid)
        assertEquals(emptyList<SportsGame>(), found.onNow)
        assertEquals(listOf("Golf"), found.later.map { it.programme.title })
    }

    @Test
    fun sportsAreKeptTenMinutesOrUntilTheGuideChanges() = runBlocking {
        val (pid, src) = sportsPlaylist()
        db.channels().insertAll(listOf(sportsChannel(pid, "Alpha Sports", "$src:a")))
        db.epg().insertProgrammes(listOf(game("$src:a", "Lakers at Celtics")))
        assertEquals(1, sports.sports(pid).onNow.size)
        db.epg().insertProgrammes(listOf(game("$src:a", "Bulls at Knicks", start = at - 10 * 60_000L)))
        assertEquals("kept", 1, sports.sports(pid).onNow.size)
        time += 11 * 60_000L
        assertEquals("ten minutes later", 2, sports.sports(pid).onNow.size)
        db.epg().insertProgrammes(listOf(game("$src:a", "Heat at Magic", start = at - 5 * 60_000L)))
        sports.setEpgOffset(src, 1) // a new guide version
        assertEquals("the guide changed", 3, sports.sports(pid).onNow.size)
    }

    private suspend fun playlist(name: String, xtreamServer: String? = null, enabled: Boolean = true) = db.playlists().insert(
        PlaylistEntity(
            name = name, type = if (xtreamServer != null) PlaylistType.XTREAM else PlaylistType.M3U_URL, url = "u",
            xtreamServer = xtreamServer, xtreamUser = xtreamServer?.let { "u" }, enabled = enabled,
        ),
    )

    /** A row after the playlist's others (so a wrong pick among equals shows). */
    private suspend fun channel(pid: Long, name: String, tvgId: String? = null, epgRef: String? = null, group: String? = null, hidden: Boolean = false): ChannelEntity {
        val n = db.channels().count(pid)
        db.channels().insertAll(
            listOf(
                ChannelEntity(
                    playlistId = pid, stableKey = "k$n", number = n + 1, name = name, groupName = group, logoUrl = null, streamUrl = "s$pid-$n",
                    tvgId = tvgId, tvgName = null, userAgent = null, referrer = null, epgRef = epgRef, logoFallback = null,
                    catchupDays = null, sortIndex = n, syncStamp = 1, hidden = hidden,
                ),
            ),
        )
        return db.channels().byKey(pid, "k$n")!!
    }

    @Test
    fun elsewhereFindsEveryOtherLinkAndSkipsWhatTheViewerHid() = runBlocking {
        val own = playlist("Own")
        val viewer = channel(own, "UK: News One FHD", tvgId = "news1.uk")
        channel(own, "News One")
        val a1 = playlist("A1", xtreamServer = "http://S:80")
        channel(a1, "News One +1", tvgId = "news1.uk")
        channel(a1, "News One HD", tvgId = "NEWS1.UK")
        // A1's login in another list: its own link, so it counts too (email, 27 Dec: three lists of one login).
        val a2 = playlist("A2", xtreamServer = "http://s:80")
        channel(a2, "News One", tvgId = "news1.uk")
        channel(playlist("Guide"), "N1", epgRef = "7:news1.uk")
        val names = playlist("Names")
        channel(names, "DE: News One")
        channel(names, "News One", hidden = true)
        channel(names, "News One", group = "Secret")
        db.organise().putGroupPref(GroupPrefEntity(names, "Secret", hidden = true))
        val shown = channel(names, "News One")
        channel(playlist("Off", enabled = false), "News One", tvgId = "news1.uk")

        val found = repo.elsewhere(viewer)
        assertEquals(listOf("A1/News One HD", "A2/News One", "Guide/N1", "Names/News One"), found.map { "${it.playlist.name}/${it.channel.name}" })
        assertEquals("not the hidden ones", shown.id, found.last().channel.id)

        val alpha = channel(own, "Alpha", tvgId = "1346")
        channel(names, "Beta", tvgId = "1346")
        assertEquals("numbers are no proof", emptyList<PlaylistChannel>(), repo.elsewhere(alpha))
    }

    @Test
    fun searchCanPutFavoritesFirst() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf("News One", "News Two", "News Three").mapIndexed { i, n ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "News", logoUrl = null, streamUrl = "s$i",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        db.favorites().toggle(pid, "News Three", nowMs = 1)
        val plain = repo.search(pid, "news").channels.map { it.name }
        val favFirst = repo.search(pid, "news", favoritesFirst = true).channels.map { it.name }
        assertEquals("News Three", favFirst.first())
        assertEquals(plain.filter { it != "News Three" }, favFirst.drop(1))
    }

    @Test
    fun resetOrderGoesBackToThePlaylistOrder() = runBlocking {
        val pid = seed()
        repo.reorder(pid, Category.Group("News"), listOf("D", "C", "A"))
        repo.reorder(pid, Category.All, listOf("B", "A", "C", "D"))
        suspend fun names(c: Category) = db.channels().listRaw(ChannelQuery.select(pid, c, ChannelSort.MANUAL, includeHidden = true)).map { it.name }
        assertNotEquals(listOf("A", "B", "C", "D"), names(Category.All))
        repo.resetOrder(pid, Category.Group("News"))
        assertEquals(listOf("A", "C", "D"), names(Category.Group("News")))
        repo.resetOrder(pid, Category.All)
        assertEquals(listOf("A", "B", "C", "D"), names(Category.All))
    }

    @Test
    fun resetGroupOrderForgetsTheManualGroupOrder() = runBlocking {
        val pid = seed()
        repo.reorderGroups(pid, listOf("Sports", "News"))
        repo.resetGroupOrder(pid)
        assertTrue(db.organise().groupPrefs(pid).all { it.position == null })
    }

    /** One channel listed three times (multi-source): its repeats carry the "#k" suffix [StableKeyAssigner] gives them. */
    private suspend fun seedRepeats(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf(
                Triple("News One", "http://logo/n.png", "ch.one"),
                Triple("News One", "http://logo/n.png", "ch.one"),
                Triple("News One", "http://logo/n.png", "ch.one"),
                Triple("Sport Two", "http://logo/s.png", "ch.two"),
            ).mapIndexed { i, (n, logo, id) ->
                ChannelEntity(
                    playlistId = pid,
                    stableKey = if (i < 3) if (i == 0) "ch.one" else "ch.one#$i" else "ch.two",
                    number = i + 1, name = n, groupName = "News", logoUrl = logo, streamUrl = "s$i",
                    tvgId = id, tvgName = null, userAgent = null, referrer = null, epgRef = "1:$id", logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        return pid
    }

    @Test
    fun repeatsPlayAsOneChannelWhenTheSettingIsOn() = runBlocking {
        val pid = seedRepeats()
        val folded = ChannelRepository(db, clock = { 1_000L }, repeatsAsSources = kotlinx.coroutines.flow.MutableStateFlow(true))
        val own = db.channels().byKey(pid, "ch.one")!!
        // Zapping treats the three rows as one channel: from the first link the next channel is Sport Two.
        assertEquals("Sport Two", folded.neighbor(pid, Category.All, own, forward = true)?.name)
        // The repeat rows don't shift positions: the first link of News One is row 0.
        assertEquals(0, folded.positionOf(pid, Category.All, own))
        // The same channel's repeats are its extra sources.
        val siblings = folded.siblingSources(own)
        assertEquals(listOf("s1", "s2"), siblings.map { it.channel.streamUrl })
        // A number picks the place as listed: News One's repeats aren't rows, so place 2 is Sport Two.
        assertEquals("Sport Two", folded.channelAt(pid, Category.All, 2)?.name)
        assertEquals(null, folded.channelAt(pid, Category.All, 3))
    }

    /** Reddit (Mi Box user): favourites from every enabled playlist in one list, playlist by playlist; hidden channels stay out. */
    @Test
    fun favoritesFromAllPlaylistsListsEveryEnabledPlaylistsFavorites() = runBlocking {
        fun channels(pid: Long, vararg names: String) = names.mapIndexed { i, n ->
            ChannelEntity(
                playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$pid-$i",
                tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                catchupDays = null, sortIndex = i + 1, syncStamp = 1,
            )
        }
        val home = db.playlists().insert(PlaylistEntity(name = "Home", type = PlaylistType.M3U_URL, url = "u1", sortIndex = 0))
        val sport = db.playlists().insert(PlaylistEntity(name = "Sport", type = PlaylistType.M3U_URL, url = "u2", sortIndex = 1))
        val off = db.playlists().insert(PlaylistEntity(name = "Off", type = PlaylistType.M3U_URL, url = "u3", sortIndex = 2, enabled = false))
        db.channels().insertAll(channels(home, "News", "Movies", "Kids") + channels(sport, "Arena", "Goal") + channels(off, "Old"))
        db.favorites().toggle(home, "Movies", nowMs = 1)
        db.favorites().toggle(sport, "Goal", nowMs = 2)
        db.favorites().toggle(home, "Kids", nowMs = 3)
        db.favorites().toggle(off, "Old", nowMs = 4)
        db.channels().setHidden(home, listOf("Kids"), true)
        assertEquals(listOf("Movies", "Goal"), repo.list(home, Category.AllFavorites).map { it.name })
        assertEquals("the same from any playlist", listOf("Movies", "Goal"), repo.list(sport, Category.AllFavorites).map { it.name })
        assertEquals("zapping crosses playlists", "Goal", repo.neighbor(home, Category.AllFavorites, db.channels().byKey(home, "Movies")!!, forward = true)?.name)
    }

    /** GitHub #139 (zlxyc): every channel of every enabled playlist in one group, playlist by playlist; hidden ones stay out. */
    @Test
    fun allChannelsInAllPlaylistsListsEveryEnabledPlaylist() = runBlocking {
        fun channels(pid: Long, vararg names: String) = names.mapIndexed { i, n ->
            ChannelEntity(
                playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$pid-$i",
                tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                catchupDays = null, sortIndex = i + 1, syncStamp = 1,
            )
        }
        val home = db.playlists().insert(PlaylistEntity(name = "Home", type = PlaylistType.M3U_URL, url = "u1", sortIndex = 0))
        val sport = db.playlists().insert(PlaylistEntity(name = "Sport", type = PlaylistType.M3U_URL, url = "u2", sortIndex = 1))
        val off = db.playlists().insert(PlaylistEntity(name = "Off", type = PlaylistType.M3U_URL, url = "u3", sortIndex = 2, enabled = false))
        db.channels().insertAll(channels(sport, "Arena", "Goal") + channels(home, "News", "Movies", "Kids") + channels(off, "Old"))
        db.channels().setHidden(home, listOf("Kids"), true)
        assertEquals(listOf("News", "Movies", "Arena", "Goal"), repo.list(home, Category.AllChannels).map { it.name })
        assertEquals("the same from any playlist", listOf("News", "Movies", "Arena", "Goal"), repo.list(sport, Category.AllChannels).map { it.name })
        assertEquals("zapping crosses playlists", "Arena", repo.neighbor(home, Category.AllChannels, db.channels().byKey(home, "Movies")!!, forward = true)?.name)
        assertEquals("remembered as the last group", Category.AllChannels, Category.restore(Category.remember(Category.AllChannels)))
    }

    /** Juan Carlos (email): Global favorites in his own order, mixing playlists; ones he hasn't placed follow, as before. */
    @Test
    fun globalFavoritesFollowTheViewersOwnOrderAcrossPlaylists() = runBlocking {
        fun channels(pid: Long, vararg names: String) = names.mapIndexed { i, n ->
            ChannelEntity(
                playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$pid-$i",
                tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                catchupDays = null, sortIndex = i + 1, syncStamp = 1,
            )
        }
        val home = db.playlists().insert(PlaylistEntity(name = "Home", type = PlaylistType.M3U_URL, url = "u1", sortIndex = 0))
        val sport = db.playlists().insert(PlaylistEntity(name = "Sport", type = PlaylistType.M3U_URL, url = "u2", sortIndex = 1))
        db.channels().insertAll(channels(home, "News", "Movies") + channels(sport, "Arena", "Goal"))
        db.favorites().toggle(home, "News", nowMs = 1)
        db.favorites().toggle(home, "Movies", nowMs = 2)
        db.favorites().toggle(sport, "Arena", nowMs = 3)
        db.favorites().toggle(sport, "Goal", nowMs = 4)
        assertEquals("playlist by playlist until arranged", listOf("News", "Movies", "Arena", "Goal"), repo.list(home, Category.AllFavorites).map { it.name })
        repo.reorderGlobalFavorites(listOf(sport to "Goal", home to "Movies", sport to "Arena"))
        assertEquals(listOf("Goal", "Movies", "Arena", "News"), repo.list(home, Category.AllFavorites).map { it.name })
        assertEquals("each playlist's own Favorites keep their order", listOf("News", "Movies"), repo.list(home, Category.Favorites).map { it.name })
    }

    /** Owner 11 Dec (TiviMate's "All playlists"): what was watched last in any enabled playlist, newest first; hidden channels stay out. */
    @Test
    fun recentFromAllPlaylistsListsEveryEnabledPlaylistsHistory() = runBlocking {
        fun channels(pid: Long, vararg names: String) = names.mapIndexed { i, n ->
            ChannelEntity(
                playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$pid-$i",
                tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                catchupDays = null, sortIndex = i + 1, syncStamp = 1,
            )
        }
        val home = db.playlists().insert(PlaylistEntity(name = "Home", type = PlaylistType.M3U_URL, url = "u1", sortIndex = 0))
        val sport = db.playlists().insert(PlaylistEntity(name = "Sport", type = PlaylistType.M3U_URL, url = "u2", sortIndex = 1))
        val off = db.playlists().insert(PlaylistEntity(name = "Off", type = PlaylistType.M3U_URL, url = "u3", sortIndex = 2, enabled = false))
        db.channels().insertAll(channels(home, "News", "Movies", "Kids") + channels(sport, "Arena", "Goal") + channels(off, "Old"))
        db.history().record(home, "Movies", nowMs = 1, watchedSec = 5)
        db.history().record(sport, "Goal", nowMs = 3, watchedSec = 5)
        db.history().record(home, "News", nowMs = 2, watchedSec = 5)
        db.history().record(home, "Kids", nowMs = 4, watchedSec = 5)
        db.history().record(off, "Old", nowMs = 5, watchedSec = 5)
        db.channels().setHidden(home, listOf("Kids"), true)
        assertEquals(listOf("Goal", "News", "Movies"), repo.list(home, Category.AllRecent).map { it.name })
        assertEquals("the same from any playlist", listOf("Goal", "News", "Movies"), repo.list(sport, Category.AllRecent).map { it.name })
    }

    /** The browsing list is folded by its query, so its size (placeholders included) and positions match zapping's. */
    @Test
    fun theFoldedListCountsOneRowPerChannel() = runBlocking {
        val pid = seedRepeats()
        val source = db.channels().pageChannelsRaw(ChannelQuery.select(pid, Category.All, ChannelSort.PLAYLIST, foldRepeats = true))
        val page = source.load(androidx.paging.PagingSource.LoadParams.Refresh(0, 60, true)) as androidx.paging.PagingSource.LoadResult.Page
        assertEquals(listOf("News One", "Sport Two"), page.data.map { it.name })
        assertEquals(0, page.itemsAfter)
    }

    @Test
    fun repeatsKeepTheirRowsWhenTheSettingIsOff() = runBlocking {
        val pid = seedRepeats()
        val own = db.channels().byKey(pid, "ch.one")!!
        assertEquals("News One", repo.neighbor(pid, Category.All, own, forward = true)?.name)
        assertEquals(0, repo.positionOf(pid, Category.All, own))
        assertEquals(2, repo.positionOf(pid, Category.All, db.channels().byKey(pid, "ch.one#2")!!))
    }

    /** imd-tv idea (0.7.4): the viewer's own channel number; a taken one swaps, and both stay through a playlist update. */
    @Test
    fun ownNumbersSwapAndSurviveAnUpdate() = runBlocking {
        val pid = seed() // A 1, B 2, C 3, D 4
        assertEquals("swapped with B", "B", repo.setNumber(db.channels().byKey(pid, "D")!!, 2))
        assertEquals(null, repo.setNumber(db.channels().byKey(pid, "A")!!, 40))
        fun numbers() = runBlocking { listOf("A", "B", "C", "D").map { db.channels().byKey(pid, it)!!.number } }
        assertEquals(listOf(40, 4, 3, 2), numbers())
        // The playlist loads again with its own numbers.
        db.channels().upsertBlocking(pid, listOf("A" to "News", "B" to "Sports", "C" to "News", "D" to "News").mapIndexed { i, (n, g) ->
            ChannelEntity(
                playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = g, logoUrl = null, streamUrl = "s$n",
                tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = "1:$n", logoFallback = null,
                catchupDays = null, sortIndex = i + 1, syncStamp = 2,
            )
        })
        assertEquals(listOf(40, 4, 3, 2), numbers())
        assertEquals("D", repo.byNumber(pid, 2)?.name)
    }

    /** imd-tv idea (0.7.4): a Catch-up group with every channel that has an archive. */
    @Test
    fun catchUpListsTheChannelsWithAnArchive() = runBlocking {
        val pid = seed() // A, B, C, D: no archive
        db.channels().insertAll(
            listOf(Triple("E", 3, null), Triple("F", null, "xc"), Triple("G", 0, null)).mapIndexed { i, (n, days, type) ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = 10 + i, name = n, groupName = "Films", logoUrl = null, streamUrl = "s$n",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = days, sortIndex = 10 + i, syncStamp = 1, catchupType = type,
                )
            },
        )
        assertEquals(listOf("E", "F"), repo.list(pid, Category.CatchUp).map { it.name })
        assertEquals(Category.CatchUp, Category.restore(Category.remember(Category.CatchUp)))
    }
}

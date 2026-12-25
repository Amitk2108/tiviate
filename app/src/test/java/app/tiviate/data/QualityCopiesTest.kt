package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.match.QualityFamily
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #202 (Romerski): "Show a channel's quality copies as one". */
@RunWith(AndroidJUnit4::class)
class QualityCopiesTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()

    @After
    fun tearDown() = db.close()

    private fun repo(quality: PreferredQuality?) = ChannelRepository(db, clock = { 1_000L }, qualityFirst = flowOf(quality?.rank ?: 0))

    private fun row(pid: Long, i: Int, name: String, group: String, ranked: Boolean = true) = ChannelEntity(
        playlistId = pid, stableKey = "k$i", number = i, name = name, groupName = group, logoUrl = null, streamUrl = "s$pid-$i",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
        catchupDays = null, sortIndex = i, syncStamp = 1,
        qualityFamily = if (ranked) QualityFamily.of(name) else null, qualityRank = if (ranked) QualityFamily.rank(name) else 0,
    )

    private suspend fun seed(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.XTREAM, url = "u"))
        db.channels().insertAll(
            listOf(
                "DAZN F1 4K" to "Sports", "News" to "News", "DAZN F1 FHD" to "Sports", "DAZN F1 HD" to "Sports", "DAZN F1 SD" to "Sports",
                "DE: Sport1 HD" to "Sports", "TR: Sport1 HD" to "Sports", "Eurosport 1 4K" to "Sports", "Eurosport 1 FHD" to "Sports",
                "Arte HD" to "Culture", "Arte SD" to "Docs",
            ).mapIndexed { i, (n, g) -> row(pid, i + 1, n, g) },
        )
        return pid
    }

    private suspend fun all(pid: Long, quality: PreferredQuality?, category: Category = Category.All) =
        db.channels().listRaw(ChannelQuery.select(pid, category, ChannelSort.PLAYLIST, qualityFirst = quality?.rank ?: 0)).map { it.name }

    private suspend fun key(pid: Long, name: String) = db.channels().allInPlaylist(pid).first { it.name == name }

    @Test
    fun eachChannelShowsOnceAsTheCopyOfTheChosenQualityInItsOwnPlace() = runBlocking {
        val pid = seed()
        val others = listOf("DE: Sport1 HD", "TR: Sport1 HD")
        assertEquals(listOf("DAZN F1 4K", "News") + others + listOf("Eurosport 1 4K", "Arte HD"), all(pid, PreferredQuality.BEST))
        assertEquals(listOf("News", "DAZN F1 FHD") + others + listOf("Eurosport 1 FHD", "Arte HD"), all(pid, PreferredQuality.FULL_HD))
        // HD: the exact copy, else the best below (Arte), else the nearest above (Eurosport has no HD or lower).
        assertEquals(listOf("News", "DAZN F1 HD") + others + listOf("Eurosport 1 FHD", "Arte HD"), all(pid, PreferredQuality.HD))
        assertEquals(listOf("News", "DAZN F1 SD") + others + listOf("Eurosport 1 FHD", "Arte SD"), all(pid, PreferredQuality.SD))
    }

    @Test
    fun theFoldedListCountsAndZapsOneRowPerChannel() = runBlocking {
        val pid = seed()
        val source = db.channels().pageChannelsRaw(ChannelQuery.select(pid, Category.Group("Sports"), ChannelSort.PLAYLIST, qualityFirst = PreferredQuality.FULL_HD.rank))
        val page = source.load(androidx.paging.PagingSource.LoadParams.Refresh(0, 60, true)) as androidx.paging.PagingSource.LoadResult.Page
        assertEquals(listOf("DAZN F1 FHD", "DE: Sport1 HD", "TR: Sport1 HD", "Eurosport 1 FHD"), page.data.map { it.name })
        assertEquals(0, page.itemsAfter)
        val repo = repo(PreferredQuality.FULL_HD)
        assertEquals("DE: Sport1 HD", repo.neighbor(pid, Category.Group("Sports"), key(pid, "DAZN F1 FHD"), forward = true)?.name)
        assertFalse(repo.contains(pid, Category.All, key(pid, "DAZN F1 4K")))
    }

    @Test
    fun aCopyAloneInItsListStays() = runBlocking {
        val pid = seed()
        assertEquals(listOf("Arte HD"), all(pid, PreferredQuality.SD, Category.Group("Culture")))
        assertEquals(listOf("Arte SD"), all(pid, PreferredQuality.BEST, Category.Group("Docs")))
    }

    @Test
    fun favouritesAndOwnGroupsKeepEveryCopy() = runBlocking {
        val pid = seed()
        val copies = listOf("DAZN F1 4K", "DAZN F1 FHD", "DAZN F1 HD")
        copies.forEachIndexed { i, n -> db.favorites().toggle(pid, key(pid, n).stableKey, nowMs = i.toLong()) }
        val repo = repo(PreferredQuality.BEST)
        val group = repo.createCustomGroup(pid, "Mine")!!
        repo.addToCustomGroup(group, pid, copies.map { key(pid, it).stableKey })
        for (category in listOf(Category.Favorites, Category.Custom(group, "Mine"))) {
            assertTrue(category.toString(), copies.all { repo.contains(pid, category, key(pid, it)) })
        }
    }

    @Test
    fun theKeptRowPlaysItsOtherCopiesAsSourcesBestSuitedFirst() = runBlocking {
        val pid = seed()
        // Another playlist's copy is never one of them.
        val other = db.playlists().insert(PlaylistEntity(name = "Q", type = PlaylistType.XTREAM, url = "v"))
        db.channels().insertAll(listOf(row(other, 1, "DAZN F1 HD", "Sports")))
        val fhd = key(pid, "DAZN F1 FHD")
        val sources = repo(PreferredQuality.FULL_HD).siblingSources(fhd)
        assertEquals(listOf("DAZN F1 HD", "DAZN F1 SD", "DAZN F1 4K"), sources.map { it.channel.name })
        assertTrue(sources.all { it.playlist.id == pid })
        assertEquals("the same for the best", listOf("DAZN F1 FHD", "DAZN F1 HD", "DAZN F1 SD"), repo(PreferredQuality.BEST).siblingSources(key(pid, "DAZN F1 4K")).map { it.channel.name })
        assertEquals("other channels' copies stay theirs", emptyList<String>(), repo(PreferredQuality.BEST).siblingSources(key(pid, "DE: Sport1 HD")).map { it.channel.name })
    }

    @Test
    fun hiddenCopiesNeitherShowNorPlay() = runBlocking {
        val pid = seed()
        db.channels().setHidden(pid, listOf(key(pid, "DAZN F1 4K").stableKey), true)
        assertEquals(listOf("News", "DAZN F1 FHD"), all(pid, PreferredQuality.BEST).take(2))
        assertEquals(listOf("DAZN F1 HD", "DAZN F1 SD"), repo(PreferredQuality.BEST).siblingSources(key(pid, "DAZN F1 FHD")).map { it.channel.name })
    }

    @Test
    fun searchShowsOneRowPerChannel() = runBlocking {
        val pid = seed()
        assertEquals(listOf("DAZN F1 HD"), repo(PreferredQuality.HD).searchChannels(pid, "dazn").map { it.name })
        assertEquals(listOf("DE: Sport1 HD", "TR: Sport1 HD"), repo(PreferredQuality.HD).searchChannels(pid, "sport1").map { it.name })
    }

    @Test
    fun offChangesNothing() = runBlocking {
        val pid = seed()
        assertEquals(db.channels().allInPlaylist(pid).map { it.name }, all(pid, null))
        val repo = repo(null)
        assertTrue(repo.contains(pid, Category.All, key(pid, "DAZN F1 4K")))
        assertEquals(4, repo.searchChannels(pid, "dazn").size)
        assertEquals(emptyList<String>(), repo.siblingSources(key(pid, "DAZN F1 FHD")).map { it.channel.name })
    }

    @Test
    fun rowsFromBeforeGetTheirFamilyTheFirstTimeTheSettingIsUsed() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.XTREAM, url = "u"))
        db.channels().insertAll(listOf(row(pid, 1, "Arte HD", "Culture", ranked = false), row(pid, 2, "Arte SD", "Culture", ranked = false)))
        assertEquals(listOf("Arte HD", "Arte SD"), all(pid, PreferredQuality.SD))
        repo(PreferredQuality.SD).page(pid, Category.All).first()
        assertEquals(listOf("Arte SD"), all(pid, PreferredQuality.SD))
        assertEquals(listOf("arte" to 3, "arte" to 1), db.channels().allInPlaylist(pid).map { it.qualityFamily to it.qualityRank })
    }
}

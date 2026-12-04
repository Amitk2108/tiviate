package app.tiviate.data.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.EpgChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** imd-tv ideas (0.7.4): a channel's copy lends its guide when matching loosely; "No guide" stays without one. */
@RunWith(AndroidJUnit4::class)
class EpgLinkerTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()

    @After
    fun tearDown() = db.close()

    private suspend fun seed(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        db.epg().insertChannels(listOf(EpgChannelEntity(src, "bbc1.uk", "BBC1 London", null), EpgChannelEntity(src, "news.uk", "News Now", null)))
        db.channels().insertAll(
            listOf("UK: BBC One HD" to "bbc1.uk", "BBC One FHD" to null, "News Now" to null).mapIndexed { i, (n, tvg) ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = "G", logoUrl = null, streamUrl = "s$i",
                    tvgId = tvg, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        return pid
    }

    private suspend fun guides(pid: Long) = db.channels().allInPlaylist(pid).associate { it.name to it.epgRef?.substringAfter(':') }

    /**
     * GitHub discussion #50: turning "Match guides more loosely" or "by channel id only" on crashed (Settings relinks from
     * the main thread, and the link writes blocked it). A database like the app's (no main-thread allowance) must work.
     */
    @Test
    fun relinkingFromTheMainThreadDoesNotCrash() = runBlocking {
        val appLike = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java).build()
        try {
            val pid = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val pid = appLike.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
                val src = appLike.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
                appLike.epg().insertChannels(listOf(EpgChannelEntity(src, "news.uk", "News Now", null)))
                appLike.channels().insertAll(listOf(
                    ChannelEntity(
                        playlistId = pid, stableKey = "n", number = 1, name = "News Now", groupName = "G", logoUrl = null, streamUrl = "s",
                        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                        catchupDays = null, sortIndex = 1, syncStamp = 1,
                    ),
                ))
                pid
            }
            EpgLinker(appLike, loose = true, idOnly = true).relink(pid) // on the test's main thread, as Settings does
            EpgLinker(appLike, loose = true).relink(pid)
            assertEquals("News Now", appLike.channels().allInPlaylist(pid).single().name)
        } finally {
            appLike.close()
        }
    }

    @Test
    fun aChannelWithoutAGuideTakesItsCopysWhenMatchingLoosely() = runBlocking {
        val pid = seed()
        EpgLinker(db).relink(pid)
        assertEquals(mapOf("UK: BBC One HD" to "bbc1.uk", "BBC One FHD" to null, "News Now" to "news.uk"), guides(pid))
        EpgLinker(db, loose = true).relink(pid)
        assertEquals("bbc1.uk", guides(pid)["BBC One FHD"])
    }

    @Test
    fun noGuideStaysWithoutOne() = runBlocking {
        val pid = seed()
        db.channels().setNoGuide(db.channels().byKey(pid, "News Now")!!.id)
        EpgLinker(db, loose = true).relink(pid)
        assertEquals(null, guides(pid)["News Now"])
        assertEquals(EpgLinker.NO_GUIDE, db.channels().byKey(pid, "News Now")!!.epgOverride)
    }
}

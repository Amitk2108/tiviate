package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SportsFinderTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()
    private val now = 1_800_000_000_000L
    private val finder = SportsFinder(db, clock = { now }, guideVersion = { 1L })

    @After
    fun tearDown() = db.close()

    private fun channel(pid: Long, n: Int, name: String, group: String, ref: String) = ChannelEntity(
        playlistId = pid, stableKey = name, number = n, name = name, groupName = group, logoUrl = null, streamUrl = "s$n",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = ref, logoFallback = null,
        catchupDays = null, sortIndex = n, syncStamp = 1,
    )

    /**
     * GitHub #205 (Romerski): the database's first sift missed "Deportes" channels and "ACB" / "EuroCup" titles, so
     * SportsDetector, which knows them, never saw these games when the guide gives no sports category.
     */
    @Test
    fun deportesChannelsAndAcbOrEurocupTitlesReachSports() = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        db.channels().insertAll(
            listOf(
                channel(pid, 1, "Movistar Deportes", "España", "$src:md"),
                channel(pid, 2, "Sky Sports Arena", "UK", "$src:ss"),
                channel(pid, 3, "Cocina Hoy", "España", "$src:ck"),
            ),
        )
        val hour = 3_600_000L
        db.epg().insertProgrammes(
            listOf(
                // No category from the guide: a matchup on a channel whose name says sports in Spanish.
                ProgrammeEntity(sourceId = src, epgRef = "$src:md", startMs = now - hour / 2, stopMs = now + hour, title = "Real Madrid - Barça", generation = 0),
                // No matchup words: the league names it.
                ProgrammeEntity(sourceId = src, epgRef = "$src:ss", startMs = now + hour, stopMs = now + 3 * hour, title = "EuroCup: Valencia Basket", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:ss", startMs = now + 4 * hour, stopMs = now + 6 * hour, title = "Liga ACB: Unicaja Málaga", generation = 0),
                // A cooking show stays out.
                ProgrammeEntity(sourceId = src, epgRef = "$src:ck", startMs = now - hour / 2, stopMs = now + hour, title = "Recetas de Navidad", generation = 0),
            ),
        )
        val found = finder.find(pid, on = Dispatchers.Unconfined)
        assertEquals(listOf("Real Madrid - Barça"), found.onNow.map { it.programme.title })
        assertEquals(listOf("EuroCup: Valencia Basket", "Liga ACB: Unicaja Málaga"), found.later.map { it.programme.title })
    }
}

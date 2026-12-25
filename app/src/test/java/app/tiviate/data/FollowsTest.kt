package app.tiviate.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.xtream.XtreamEpisode
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.VodMarkEntity
import app.tiviate.data.sync.SyncHarness
import app.tiviate.data.sync.text
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** "Notify me" on a series: the daily check finds new episodes, notifies once and tags the series until its page opens. */
@RunWith(AndroidJUnit4::class)
class FollowsTest {
    private val h = SyncHarness()
    private val library = LibraryRepository(h.db, h.http)
    private val store = SettingsStore.forFile(File.createTempFile("settings", ".preferences_pb").apply { delete() })
    private val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

    init {
        Follows.pauseMs = 0
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    @After
    fun tearDown() = h.close()

    private fun ep(season: Int, n: Int) = XtreamEpisode(season * 100L + n, season, n, "E$n", "mp4", null, null, null)

    @Test
    fun followsAreKeptAsJson() {
        val list = listOf(Follow(1, 9, "Show \"9\"", 3, 1, 3, newAt = 5), Follow(2, 4, "Other", -1))
        assertEquals(list, Follows.decode(Follows.encode(list)))
        assertNull(Follows.encode(emptyList()))
        assertEquals(emptyList<Follow>(), Follows.decode("not json"))
    }

    @Test
    fun anAddedEpisodeIsNewTheSameListIsNot() {
        val f = Follow(1, 9, "Show", 2, 1, 2)
        val (next, added) = Follows.check(f, listOf(ep(1, 1), ep(1, 2), ep(2, 1)), now = 50)
        assertEquals("S2E1", added)
        assertEquals(Follow(1, 9, "Show", 3, 2, 1, newAt = 50), next)
        assertEquals(next to null, Follows.check(next, listOf(ep(1, 1), ep(1, 2), ep(2, 1)), now = 60))
    }

    @Test
    fun theFirstCheckOnlyNotesWhatIsThereAndAnEmptyListChangesNothing() {
        val unknown = Follow(1, 9, "Show", -1)
        assertEquals(Follow(1, 9, "Show", 2, 1, 2) to null, Follows.check(unknown, listOf(ep(1, 1), ep(1, 2)), now = 50))
        val f = Follow(1, 9, "Show", 2, 1, 2)
        assertEquals(f to null, Follows.check(f, emptyList(), now = 50))
        // The provider took one away: noted, nothing new.
        assertEquals(Follow(1, 9, "Show", 1, 1, 1) to null, Follows.check(f, listOf(ep(1, 1)), now = 50))
    }

    private val seriesInfo = "/player_api.php?username=u&password=p&action=get_series_info&series_id=9"

    private fun provider(episodes: Int) {
        h.routes[seriesInfo] = {
            text((1..episodes).joinToString(",", """{"info":{},"episodes":{"1":[""", "]}}") { n -> """{"id":"${900 + n}","episode_num":$n,"title":"Part $n","container_extension":"mp4"}""" })
        }
    }

    private fun account(): Long = runBlocking {
        val pid = h.db.playlists().insert(PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"))
        h.db.vod().upsertSeriesBlocking(listOf(SeriesEntity(pid, 9, "Show 9", "Drama", null, null, null, null, null, 1, 1)))
        pid
    }

    @Test
    fun theDailyCheckNotifiesANewEpisodeOnceAndTagsTheSeriesUntilItsPageOpens() = runBlocking {
        val pid = account()
        provider(2)
        val loaded = library.seriesInfo(h.db.playlists().get(pid)!!, 9).episodes
        assertTrue(Follows.toggle(context, store, pid, 9, "Show 9", loaded))
        val notes = ArrayList<String>()
        Follows.checkAll(store, h.db, library, kids = false) { f, e -> notes += "${f.name} $e" }
        assertEquals("nothing new yet", emptyList<String>(), notes)
        provider(3)
        Follows.checkAll(store, h.db, library, kids = false) { f, e -> notes += "${f.name} $e" }
        Follows.checkAll(store, h.db, library, kids = false) { f, e -> notes += "${f.name} $e" }
        assertEquals(listOf("Show 9 S1E3"), notes)
        assertEquals(setOf(9L), Follows.newSeries(store, pid).first())
        Follows.seen(store, pid, 9)
        assertEquals(emptySet<Long>(), Follows.newSeries(store, pid).first())
        assertTrue(!Follows.toggle(context, store, pid, 9, "Show 9", null))
        assertNull(store.settings.first().followedSeries)
    }

    @Test
    fun aKidsProfileOrAHiddenAdultSeriesGetsNoNotificationButTheTagStays() = runBlocking {
        val pid = account()
        provider(2)
        Follows.toggle(context, store, pid, 9, "Show 9", null)
        Follows.checkAll(store, h.db, library, kids = false) { _, _ -> error("first check notes only") }
        provider(3)
        Follows.checkAll(store, h.db, library, kids = true) { _, _ -> error("kids profile") }
        assertEquals(setOf(9L), Follows.newSeries(store, pid).first())
        store.update { it.copy(hideAdult = true) }
        h.db.vod().addMark(VodMarkEntity(pid, LibraryRepository.seriesKey(9), LibraryRepository.ADULT, 0))
        provider(4)
        Follows.checkAll(store, h.db, library, kids = false) { _, _ -> error("hidden adult series") }
    }
}

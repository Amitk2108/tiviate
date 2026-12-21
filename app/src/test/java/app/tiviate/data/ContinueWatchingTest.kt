package app.tiviate.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.SeriesEntity
import app.tiviate.data.db.WatchProgressEntity
import app.tiviate.data.sync.SyncHarness
import app.tiviate.data.sync.text
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Continue watching: where the viewer stopped, the episode after a finished one, and cards taken off the row. */
@RunWith(AndroidJUnit4::class)
class ContinueWatchingTest {
    private val h = SyncHarness()
    private val repo = LibraryRepository(h.db, h.http)
    private val now = h.now
    private val day = 24 * 3_600_000L
    private val seriesInfo = "/player_api.php?username=u&password=p&action=get_series_info&series_id="

    @After
    fun tearDown() = h.close()

    private fun account(): Long = runBlocking {
        h.db.playlists().insert(PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"))
    }

    /** A series whose provider lists [episodes] episodes in season 1, with ids seriesId * 100 + n. */
    private fun series(pid: Long, seriesId: Long, episodes: Int, lastModified: Long? = 5) {
        h.db.vod().upsertSeriesBlocking(listOf(SeriesEntity(pid, seriesId, "Show $seriesId", "Drama", "cover$seriesId", null, null, null, null, 1, 1, lastModified = lastModified)))
        h.routes[seriesInfo + seriesId] = {
            text((1..episodes).joinToString(",", """{"info":{},"episodes":{"1":[""", "]}}") { n ->
                """{"id":"${seriesId * 100 + n}","episode_num":$n,"title":"Part $n","container_extension":"mp4","info":{"movie_image":"still${seriesId * 100 + n}"}}"""
            })
        }
    }

    private suspend fun watched(pid: Long, key: String, seriesId: Long?, at: Long, position: Long = 0, finished: Boolean = false) =
        h.db.vod().saveProgress(WatchProgressEntity(pid, key, key, null, position, 600_000, at, seriesId, finished))

    /** The row once the next episodes are looked up. */
    private suspend fun cards(pid: Long) = repo.continueWatching(pid, now, early = false).first()

    @Test
    fun whatIsKnownShowsBeforeTheNextEpisodesAreLookedUp() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        watched(pid, "movie:2", null, at = now - 2 * day, position = 60_000)
        watched(pid, "episode:901", 9, at = now - day, finished = true)
        val shown = withTimeout(10_000) { repo.continueWatching(pid, now).take(2).toList() }
        assertEquals(listOf(listOf("movie:2"), listOf("episode:901", "movie:2")), shown.map { s -> s.map { it.progress.itemKey } })
        assertEquals("episode:902", shown[1].first().next?.itemKey)
    }

    @Test
    fun aChangedLoginLooksTheNextEpisodeUpAgain() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        watched(pid, "episode:901", 9, at = now - day, finished = true)
        assertTrue(cards(pid).single().next!!.url.contains("/series/u/p/"))
        h.db.playlists().update(h.db.playlists().get(pid)!!.copy(xtreamPass = "q"))
        h.routes["/player_api.php?username=u&password=q&action=get_series_info&series_id=9"] = h.routes.getValue(seriesInfo + 9)
        val url = cards(pid).single().next!!.url
        assertTrue(url, url.contains("/series/u/q/"))
    }

    @Test
    fun finishedSeriesWithNoNextEpisodeLeaveRoomForOthers() = runBlocking {
        val pid = account()
        for (s in 1L..5L) {
            series(pid, s, 1)
            watched(pid, "episode:${s * 100 + 1}", s, at = now - s * 60_000, finished = true)
        }
        for (m in 1..30) watched(pid, "movie:$m", null, at = now - day - m * 60_000, position = 60_000)
        assertEquals(30, cards(pid).size)
    }

    @Test
    fun leavingBeforePlaybackStartsKeepsWhereItStopped() = runBlocking {
        val pid = account()
        watched(pid, "movie:2", null, at = now - day, position = 60_000)
        repo.saveProgress(VodPlay(pid, "movie:2", "Film", null, "http://x/2.mp4"), positionMs = 0, durationMs = 600_000, now = now)
        assertEquals(60_000L, h.db.vod().progress(pid, "movie:2")?.positionMs)
    }

    @Test
    fun aFinishedEpisodeLeavesOneCardForTheNext() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        // Stopped in E2 days ago, then watched E1 to the end: one card, for E2, from where it stopped.
        watched(pid, "episode:902", 9, at = now - 3 * day, position = 120_000)
        watched(pid, "episode:901", 9, at = now - day, finished = true)
        val card = cards(pid).single()
        assertEquals("episode:901", card.progress.itemKey)
        assertEquals("episode:902", card.next?.itemKey)
        assertEquals("Show 9 · S1 E2 · Part 2", card.next?.title)
        assertEquals("still902", card.next?.poster)
        assertEquals(120_000L, card.next?.startAtMs)
    }

    @Test
    fun filmsAreListedUntilFinished() = runBlocking {
        val pid = account()
        watched(pid, "movie:1", null, at = now - day, finished = true)
        watched(pid, "movie:2", null, at = now - 2 * day, position = 60_000)
        assertEquals(listOf("movie:2"), cards(pid).map { it.progress.itemKey })
        assertEquals(null, cards(pid).single().next)
    }

    @Test
    fun aSeriesFinishedLongAgoIsNotListed() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        watched(pid, "episode:901", 9, at = now - 61 * day, finished = true)
        assertEquals(emptyList<Resume>(), cards(pid))
        assertEquals("nothing asked of the provider", 0, h.server.requestCount)
    }

    @Test
    fun afterTheLastEpisodeTheCardGoesUntilNewOnesArrive() = runBlocking {
        val pid = account()
        series(pid, 9, 2)
        watched(pid, "episode:902", 9, at = now - day, finished = true)
        assertEquals(emptyList<Resume>(), cards(pid))
        series(pid, 9, 3, lastModified = 6) // the provider added an episode
        assertEquals("episode:903", cards(pid).single().next?.itemKey)
    }

    @Test
    fun theProviderIsAskedOncePerSeries() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        series(pid, 8, 3)
        watched(pid, "episode:901", 9, at = now - day, finished = true)
        watched(pid, "episode:801", 8, at = now - 2 * day, finished = true)
        repeat(3) { assertEquals(listOf("episode:902", "episode:802"), cards(pid).map { it.next?.itemKey }) }
        assertEquals(2, h.server.requestCount)
    }

    @Test
    fun theNextEpisodeIsRememberedOverARestart() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        watched(pid, "episode:901", 9, at = now - day, finished = true)
        assertEquals("episode:902", cards(pid).single().next?.itemKey)
        val restarted = LibraryRepository(h.db, h.http)
        val card = restarted.continueWatching(pid, now).first().single()
        assertEquals("episode:902", card.next?.itemKey)
        assertEquals("still902", card.next?.poster)
        assertEquals(1, h.server.requestCount)
    }

    @Test
    fun theFiveSeriesWatchedLastAreRememberedOverARestart() = runBlocking {
        val pid = account()
        for (s in 1L..7L) {
            series(pid, s, 2)
            watched(pid, "episode:${s * 100 + 1}", s, at = now - s * 60_000, finished = true)
        }
        assertEquals(7, cards(pid).size)
        assertEquals(7, h.server.requestCount)
        assertEquals(7, cards(pid).size)
        assertEquals("this run remembers all seven", 7, h.server.requestCount)
        val restarted = LibraryRepository(h.db, h.http)
        assertEquals(7, restarted.continueWatching(pid, now, early = false).first().size)
        assertEquals("only the two watched longest ago asked again", 9, h.server.requestCount)
    }

    @Test
    fun aSeriesOnMyListKeepsItsEpisodes() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        val p = h.db.playlists().get(pid)!!
        repo.toggleMark(pid, "series:9", LibraryRepository.MY_LIST)
        assertEquals(1, h.server.requestCount)
        assertEquals(3, LibraryRepository(h.db, h.http).seriesInfo(p, 9).episodes.size)
        assertEquals("kept, not asked again", 1, h.server.requestCount)
        series(pid, 9, 4, lastModified = 6) // the provider added an episode
        assertEquals(4, repo.seriesInfo(p, 9).episodes.size)
        assertEquals(2, h.server.requestCount)
        repo.toggleMark(pid, "series:9", LibraryRepository.MY_LIST)
        repo.seriesInfo(p, 9)
        assertEquals("off My list: asked each time", 3, h.server.requestCount)
    }

    @Test
    fun withoutADateTheLastEpisodeIsAskedAgainAfterARestart() = runBlocking {
        val pid = account()
        series(pid, 9, 1, lastModified = null)
        watched(pid, "episode:901", 9, at = now - day, finished = true)
        assertEquals(emptyList<Resume>(), cards(pid))
        series(pid, 9, 2, lastModified = null) // a new episode, and nothing says so
        assertEquals("episode:902", LibraryRepository(h.db, h.http).continueWatching(pid, now, early = false).first().single().next?.itemKey)
    }

    @Test
    fun aProviderThatDoesNotAnswerStillLeavesTheCard() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        series(pid, 8, 3)
        h.routes.remove(seriesInfo + 8)
        watched(pid, "episode:901", 9, at = now - day, finished = true)
        watched(pid, "episode:801", 8, at = now - 2 * day, finished = true)
        assertEquals(listOf("episode:902", null), cards(pid).map { it.next?.itemKey })
    }

    @Test
    fun onlyTheFirstTenFinishedSeriesAreLookedUp() = runBlocking {
        val pid = account()
        for (s in 1L..12L) {
            series(pid, s, 2)
            watched(pid, "episode:${s * 100 + 1}", s, at = now - s * 60_000, finished = true)
        }
        assertEquals(10, cards(pid).size)
        assertEquals(10, h.server.requestCount)
    }

    @Test
    fun aRemovedCardStaysAwayUntilWatchedAgain() = runBlocking {
        val pid = account()
        series(pid, 9, 3)
        watched(pid, "movie:1", null, at = now - 2 * day, position = 60_000)
        watched(pid, "episode:902", 9, at = now - day, position = 30_000)
        watched(pid, "episode:801", 8, at = now - day, position = 30_000)
        val removedAt = now - 60_000
        cards(pid).filter { it.progress.itemKey != "episode:801" }.forEach { repo.removeFromContinueWatching(it.progress, now = removedAt) }
        assertEquals(listOf("episode:801"), cards(pid).map { it.progress.itemKey })
        // Watching again brings them back; for a series any of its episodes does.
        watched(pid, "movie:1", null, at = now, position = 90_000)
        watched(pid, "episode:903", 9, at = now, position = 10_000)
        assertEquals(setOf("movie:1", "episode:903", "episode:801"), cards(pid).map { it.progress.itemKey }.toSet())
    }
}

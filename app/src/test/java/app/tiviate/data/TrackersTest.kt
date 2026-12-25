package app.tiviate.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Trakt and Simkl: connecting with a code, tokens, scrobbles, history, the lists and what matches the library. */
@RunWith(AndroidJUnit4::class)
class TrackersTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = MockWebServer()
    private val routes = HashMap<String, (RecordedRequest) -> MockResponse>()
    private val seen = CopyOnWriteArrayList<RecordedRequest>()
    private var now = 1_800_000_000_000L
    private val settings = SettingsStore.forFile(File(context.filesDir, "trackers-${System.nanoTime()}.preferences_pb"))
    private val dir = File(context.filesDir, "trackers-${System.nanoTime()}")
    private val base: String
    private val trackers: Trackers
    private val traktId = Tracker.TRAKT.clientId(AppSettings())
    private val simklId = Tracker.SIMKL.clientId(AppSettings())

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                val path = request.path.orEmpty()
                val key = routes.keys.sortedByDescending { it.length }.firstOrNull { path.startsWith(it) }
                return key?.let { routes.getValue(it)(request) } ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
        base = server.url("/").toString().trimEnd('/')
        trackers = newTrackers()
    }

    private fun newTrackers() = Trackers(OkHttpClient(), settings, dir, "1.0", traktAuth = "$base/auth", traktApi = "$base/trakt", simklApi = "$base/simkl", now = { now })

    @After
    fun tearDown() { server.shutdown() }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun answer(body: String, code: Int = 200): (RecordedRequest) -> MockResponse = { json(body, code) }
    private fun requests(prefix: String) = seen.filter { it.path.orEmpty().startsWith(prefix) }
    private fun RecordedRequest.json() = JSONObject(body.clone().readUtf8())
    private fun RecordedRequest.form() = body.clone().readUtf8().split('&').associate { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private fun connected(tracker: Tracker, access: String = "at", refresh: String? = "rt", expires: Long = now + 7 * 86_400_000L) = runBlocking {
        settings.update { tracker.withAccount(it, TrackerAccount(access, refresh, expires, "me", tracker.clientId(it))) }
    }

    private suspend fun account(tracker: Tracker) = tracker.account(settings.settings.first())

    /** A pull's routes for Trakt: one film and one series on the watchlist (over two pages), one film and two episodes watched. */
    private fun traktLists(watchedAt: String = "2026-12-01T10:00:00.000Z") {
        routes["/trakt/sync/last_activities"] = answer("""{"all":"x","movies":{"watched_at":"$watchedAt","watchlisted_at":"w"},"episodes":{"watched_at":"e"},"shows":{"watchlisted_at":"s"},"watchlist":{"updated_at":"u"},"comments":{"liked_at":"c"}}""")
        routes["/trakt/sync/watchlist/movies/added/desc"] = { r ->
            if ("page=2" in r.path.orEmpty()) json("""[{"type":"movie","movie":{"title":"Dune","year":2021,"ids":{"trakt":1,"tmdb":438631,"imdb":"tt1160419"}}}]""")
            else json("""[{"type":"movie","movie":{"title":"Carrie","year":2013,"ids":{"trakt":2,"tmdb":133805}}}]""").setHeader("X-Pagination-Page-Count", "2")
        }
        routes["/trakt/sync/watchlist/shows/added/desc"] = answer("""[{"type":"show","show":{"title":"Charmed","year":1998,"ids":{"tmdb":1981}}}]""")
        routes["/trakt/sync/watched/movies"] = answer("""[{"plays":1,"movie":{"title":"Heat","year":1995,"ids":{"tmdb":949,"imdb":"tt0113277"}}}]""")
        routes["/trakt/sync/watched/shows"] = answer("""[{"plays":2,"show":{"title":"Breaking Bad","year":2008,"ids":{"tmdb":1396}},"seasons":[{"number":1,"episodes":[{"number":1,"plays":1},{"number":2,"plays":1}]}]}]""")
    }

    @Test
    fun traktConnectsWithADeviceCodeAndNoClientSecret() = runBlocking {
        routes["/auth/oauth/device/code"] = answer("""{"device_code":"dc","user_code":"YD47JAZ4","verification_url":"https://auth.trakt.tv/activate","expires_in":600,"interval":6}""")
        val polls = AtomicInteger()
        routes["/auth/oauth/device/token"] = {
            when (polls.incrementAndGet()) {
                1 -> MockResponse().setResponseCode(400) // pending: Trakt sends the status alone
                2 -> MockResponse().setResponseCode(429)
                else -> json("""{"access_token":"at","token_type":"bearer","expires_in":604800,"refresh_token":"rt","scope":"public","created_at":1}""")
            }
        }
        routes["/trakt/users/settings"] = answer("""{"user":{"username":"amit","name":""}}""")
        val code = trackers.start(Tracker.TRAKT)
        assertEquals("YD47JAZ4", code.userCode)
        assertEquals("the page the service names", "https://auth.trakt.tv/activate", code.url)
        assertEquals("Trakt has no page with the code in it", code.url, code.qrUrl)
        assertEquals(6, code.intervalSec)
        assertEquals(now + 600_000, code.expiresAtMs)
        assertEquals(traktId, requests("/auth/oauth/device/code").single().json().getString("client_id"))
        assertEquals(PollResult.WAITING, trackers.poll(Tracker.TRAKT, code))
        assertEquals(PollResult.SLOW_DOWN, trackers.poll(Tracker.TRAKT, code))
        assertEquals(PollResult.CONNECTED, trackers.poll(Tracker.TRAKT, code))
        val ask = requests("/auth/oauth/device/token").last().json()
        assertEquals("dc", ask.getString("code"))
        assertEquals(traktId, ask.getString("client_id"))
        assertFalse("no secret: a public app", ask.has("client_secret"))
        val a = account(Tracker.TRAKT)!!
        assertEquals("at", a.access)
        assertEquals("rt", a.refresh)
        assertEquals(now + 604_800_000, a.expiresAtMs)
        assertEquals("the username when the name is empty", "amit", a.user)
        val who = requests("/trakt/users/settings").single()
        assertEquals("Bearer at", who.getHeader("Authorization"))
        assertEquals(traktId, who.getHeader("trakt-api-key"))
        assertEquals("2", who.getHeader("trakt-api-version"))
        assertFalse("tokens stay out of text", "at" in a.toString().removePrefix("TrackerAccount"))
    }

    @Test
    fun traktSaysDeclinedExpiredAndRefused() = runBlocking {
        val code = DeviceCode("dc", "X", "u", "u", 5, now + 1)
        for ((status, result) in listOf(418 to PollResult.DENIED, 410 to PollResult.EXPIRED, 404 to PollResult.FAILED, 409 to PollResult.FAILED)) {
            routes["/auth/oauth/device/token"] = { MockResponse().setResponseCode(status) }
            assertEquals("HTTP $status", result, trackers.poll(Tracker.TRAKT, code))
        }
        assertNull(account(Tracker.TRAKT))
        server.shutdown()
        assertEquals("offline: try again at the next turn", PollResult.WAITING, trackers.poll(Tracker.TRAKT, code))
    }

    @Test
    fun simklConnectsAskingToWriteAndShowsThePageWithTheCode() = runBlocking {
        routes["/simkl/oauth2/device"] = answer("""{"device_code":"d","user_code":"9AKD-PQAJ","verification_uri":"https://simkl.com/pin","verification_uri_complete":"https://simkl.com/pin?user_code=9AKD-PQAJ","expires_in":900,"interval":5}""")
        val polls = AtomicInteger()
        routes["/simkl/oauth2/token"] = {
            when (polls.incrementAndGet()) {
                1 -> json("""{"error":"authorization_pending","error_description":"not yet"}""", 400)
                2 -> json("""{"error":"slow_down"}""", 400)
                else -> json("""{"access_token":"simkl_at_x","token_type":"Bearer","expires_in":604800,"refresh_token":"simkl_rt_y","scope":"media:read media:write"}""")
            }
        }
        routes["/simkl/users/settings"] = answer("""{"user":{"name":"jane"},"account":{"id":1}}""")
        val code = trackers.start(Tracker.SIMKL)
        assertEquals("https://simkl.com/pin", code.url)
        assertEquals("https://simkl.com/pin?user_code=9AKD-PQAJ", code.qrUrl)
        val asked = requests("/simkl/oauth2/device").single().form()
        assertEquals(simklId, asked["client_id"])
        assertEquals("scrobbling and Mark watched write", "media:read media:write", asked["scope"])
        assertEquals(PollResult.WAITING, trackers.poll(Tracker.SIMKL, code))
        assertEquals(PollResult.SLOW_DOWN, trackers.poll(Tracker.SIMKL, code))
        assertEquals(PollResult.CONNECTED, trackers.poll(Tracker.SIMKL, code))
        val poll = requests("/simkl/oauth2/token").last().form()
        assertEquals("urn:ietf:params:oauth:grant-type:device_code", poll["grant_type"])
        assertEquals("d", poll["device_code"])
        assertEquals("jane", account(Tracker.SIMKL)!!.user)
        val who = requests("/simkl/users/settings").single()
        assertTrue(who.path, who.path!!.contains("client_id=$simklId") && who.path!!.contains("app-name=tiviate") && who.path!!.contains("app-version=1.0"))
        assertEquals("Bearer simkl_at_x", who.getHeader("Authorization"))
        routes["/simkl/oauth2/token"] = answer("""{"error":"expired_token"}""", 400)
        assertEquals(PollResult.EXPIRED, trackers.poll(Tracker.SIMKL, code))
        routes["/simkl/oauth2/token"] = answer("""{"error":"invalid_client"}""", 401)
        assertEquals(PollResult.FAILED, trackers.poll(Tracker.SIMKL, code))
    }

    @Test
    fun theViewersOwnClientIdIsUsedAndChangingItNeedsConnectingAgain() = runBlocking {
        settings.update { Tracker.TRAKT.withClientId(it, " mine ") }
        routes["/auth/oauth/device/code"] = answer("""{"device_code":"dc","user_code":"C","verification_url":"https://auth.trakt.tv/activate","expires_in":600,"interval":5}""")
        trackers.start(Tracker.TRAKT)
        assertEquals("mine", requests("/auth/oauth/device/code").single().json().getString("client_id"))
        connected(Tracker.TRAKT)
        assertEquals(setOf(Tracker.TRAKT), trackers.connected.first())
        settings.update { Tracker.TRAKT.withClientId(it, "another") }
        assertNull("made with another client ID", account(Tracker.TRAKT))
        assertEquals(emptySet<Tracker>(), trackers.connected.first())
        settings.update { Tracker.TRAKT.withClientId(it, null) }
        assertEquals(traktId, Tracker.TRAKT.clientId(settings.settings.first()))
    }

    @Test
    fun tokensAreRefreshedADayBeforeTheyRunOut() = runBlocking {
        connected(Tracker.TRAKT, access = "old", refresh = "r1", expires = now + 12 * 3_600_000L)
        routes["/auth/oauth/token"] = answer("""{"access_token":"new","token_type":"bearer","expires_in":604800,"refresh_token":"r2","scope":"public","created_at":1}""")
        routes["/trakt/scrobble/start"] = answer("{}", 201)
        trackers.scrobble("start", Media("Heat", 1995), 1f)
        val refresh = requests("/auth/oauth/token").single().json()
        assertEquals("r1", refresh.getString("refresh_token"))
        assertEquals("refresh_token", refresh.getString("grant_type"))
        assertEquals(traktId, refresh.getString("client_id"))
        assertTrue(refresh.has("redirect_uri"))
        assertEquals("Bearer new", requests("/trakt/scrobble/start").single().getHeader("Authorization"))
        val a = account(Tracker.TRAKT)!!
        assertEquals("Trakt's refresh tokens work once: the new one is kept", "r2", a.refresh)
        assertEquals(now + 604_800_000, a.expiresAtMs)
    }

    @Test
    fun aSignInEndedOnTheWebsiteIsForgotten() = runBlocking {
        connected(Tracker.SIMKL, expires = now + 1_000)
        routes["/simkl/oauth2/token"] = answer("""{"error":"invalid_grant","error_description":"session not found"}""", 400)
        trackers.scrobble("start", Media("Heat", 1995), 1f)
        assertNull(account(Tracker.SIMKL))
        assertTrue("nothing sent without a token", requests("/simkl/scrobble").isEmpty())
    }

    @Test
    fun a401RefreshesTheTokenOnceAndTriesAgain() = runBlocking {
        connected(Tracker.TRAKT, access = "old", refresh = "r1")
        routes["/auth/oauth/token"] = answer("""{"access_token":"new","refresh_token":"r2","expires_in":604800}""")
        val tries = AtomicInteger()
        routes["/trakt/scrobble/pause"] = { if (tries.incrementAndGet() == 1) MockResponse().setResponseCode(401) else json("{}", 201) }
        trackers.scrobble("pause", Media("Heat", 1995), 40f)
        assertEquals(listOf("Bearer old", "Bearer new"), requests("/trakt/scrobble/pause").map { it.getHeader("Authorization") })
    }

    @Test
    fun scrobblesSendTheIdsTheEpisodeAndTheProgress() = runBlocking {
        connected(Tracker.TRAKT)
        connected(Tracker.SIMKL)
        routes["/trakt/scrobble/"] = answer("{}", 201)
        routes["/simkl/scrobble/"] = answer("{}", 201)
        trackers.scrobble("start", Media("Carrie", 2013, 133805, "tt1939659"), 12.345f)
        trackers.scrobble("stop", Media("Breaking Bad", 2008, show = true, season = 1, episode = 3), 100f)
        val film = requests("/trakt/scrobble/start").single().json()
        assertEquals("Carrie", film.getJSONObject("movie").getString("title"))
        assertEquals(2013, film.getJSONObject("movie").getInt("year"))
        assertEquals(133805L, film.getJSONObject("movie").getJSONObject("ids").getLong("tmdb"))
        assertEquals("tt1939659", film.getJSONObject("movie").getJSONObject("ids").getString("imdb"))
        assertEquals(12.35, film.getDouble("progress"), 0.0001)
        val episode = requests("/simkl/scrobble/stop").single()
        assertTrue("Simkl's app parameters", episode.path!!.contains("client_id=$simklId"))
        assertEquals(simklId, episode.getHeader("simkl-api-key"))
        val e = episode.json()
        assertEquals("Breaking Bad", e.getJSONObject("show").getString("title"))
        assertEquals(1, e.getJSONObject("episode").getInt("season"))
        assertEquals(3, e.getJSONObject("episode").getInt("number"))
        assertEquals(100.0, e.getDouble("progress"), 0.0)
        assertFalse("no movie with an episode", e.has("movie"))
    }

    @Test
    fun nothingIsSentBeforeAnAccountIsConnected() = runBlocking {
        trackers.scrobble("start", Media("Heat", 1995), 5f)
        trackers.markWatched(listOf(Media("Heat", 1995)))
        trackers.pull(force = true)
        assertTrue(seen.toString(), seen.isEmpty())
    }

    @Test
    fun anOfflineStopPastEightyPercentGoesToTheHistoryWithTheNextPull() = runBlocking {
        connected(Tracker.TRAKT)
        routes["/trakt/scrobble/stop"] = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        trackers.scrobble("stop", Media("Heat", 1995, 949), 92f) // never throws: playback goes on
        trackers.scrobble("stop", Media("Ronin", 1998), 30f) // not watched: not kept
        routes["/trakt/sync/history"] = answer("""{"added":{"movies":1,"episodes":0}}""", 201)
        traktLists()
        trackers.pull(force = true)
        val sent = requests("/trakt/sync/history").single().json()
        assertEquals(1, sent.getJSONArray("movies").length())
        assertEquals("Heat", sent.getJSONArray("movies").getJSONObject(0).getString("title"))
        now += 16 * 60_000L
        trackers.pull()
        assertEquals("sent once", 1, requests("/trakt/sync/history").size)
    }

    @Test
    fun markWatchedSendsFilmsAndEachSeriesOnceWithItsEpisodes() = runBlocking {
        connected(Tracker.SIMKL)
        routes["/simkl/sync/history"] = answer("{}", 201)
        val show = Media("Breaking Bad", 2008, 1396, show = true)
        trackers.markWatched(listOf(Media("Heat", 1995), show.copy(season = 1, episode = 1), show.copy(season = 1, episode = 2), show.copy(season = 2, episode = 1)))
        val body = requests("/simkl/sync/history").single().json()
        assertEquals(1, body.getJSONArray("movies").length())
        val shows = body.getJSONArray("shows")
        assertEquals(1, shows.length())
        val seasons = shows.getJSONObject(0).getJSONArray("seasons")
        assertEquals(2, seasons.length())
        assertEquals(1, seasons.getJSONObject(0).getInt("number"))
        assertEquals(2, seasons.getJSONObject(0).getJSONArray("episodes").length())
        assertEquals(1396L, shows.getJSONObject(0).getJSONObject("ids").getLong("tmdb"))
    }

    @Test
    fun traktsListsAreReadWithTheirPagesAndSkippedWhileUnchanged() = runBlocking {
        connected(Tracker.TRAKT)
        traktLists()
        trackers.pull(force = true)
        val state = trackers.states.first().getValue(Tracker.TRAKT)
        assertEquals(listOf("Carrie", "Dune", "Charmed"), state.watchlist.map { it.title })
        assertEquals(listOf(false, false, true), state.watchlist.map { it.show })
        assertTrue("by TMDB id", state.movieWatched("Some other name", null, 949, null))
        assertTrue("by name and year", state.movieWatched("EN - Heat (1995) [4K]", null, null, null))
        assertFalse(state.movieWatched("Heat", 2014, null, null))
        assertEquals(setOf(1 to 1, 1 to 2), state.episodesWatched("Breaking Bad", 2008, null, null))
        assertTrue(requests("/trakt/sync/watchlist/movies").all { "limit=250" in it.path.orEmpty() })

        // Nothing moved: one small call, nothing fetched again.
        val fetched = requests("/trakt/sync/watched").size
        now += 16 * 60_000L
        trackers.pull()
        assertEquals(fetched, requests("/trakt/sync/watched").size)
        assertEquals(2, requests("/trakt/sync/last_activities").size)
        // Asked again within 15 minutes: not even that.
        trackers.pull()
        assertEquals(2, requests("/trakt/sync/last_activities").size)

        // A film watched elsewhere: fetched again.
        traktLists(watchedAt = "2026-12-02T10:00:00.000Z")
        routes["/trakt/sync/watched/movies"] = answer("""[{"movie":{"title":"Heat","year":1995,"ids":{"tmdb":949}}},{"movie":{"title":"Ronin","year":1998,"ids":{}}}]""")
        now += 16 * 60_000L
        trackers.pull()
        assertEquals(2, trackers.states.first().getValue(Tracker.TRAKT).watchedMovies.size)

        // Kept on the device: another start of Tiviate shows it before any pull.
        assertEquals(2, newTrackers().states.first().getValue(Tracker.TRAKT).watchedMovies.size)
    }

    @Test
    fun simklsWatchlistIsWhatIsPlannedAndTheRestIsWatched() = runBlocking {
        connected(Tracker.SIMKL)
        routes["/simkl/sync/activities"] = answer("""{"all":"x","movies":{"all":"a"},"tv_shows":{"all":"b"}}""")
        routes["/simkl/sync/all-items/movies"] = answer(
            """{"movies":[{"status":"plantowatch","movie":{"title":"Dune","year":2021,"ids":{"simkl":1,"tmdb":"438631"}}},""" +
                """{"status":"completed","movie":{"title":"Carrie","year":2013,"ids":{"imdb":"tt1939659","tmdb":null}}},{"status":"dropped","movie":{"title":"Cats","year":2019,"ids":{}}}]}""",
        )
        routes["/simkl/sync/all-items/shows"] = answer(
            """{"shows":[{"status":"plantowatch","show":{"title":"Charmed","year":1998,"ids":{"tmdb":"1981"}}},""" +
                """{"status":"watching","show":{"title":"The Walking Dead","year":2010,"ids":{}},"seasons":[{"number":1,"episodes":[{"number":2},{"number":3}]}]}]}""",
        )
        trackers.pull(force = true)
        val state = trackers.states.first().getValue(Tracker.SIMKL)
        assertEquals(listOf(Media("Dune", 2021, 438631), Media("Charmed", 1998, 1981, show = true)), state.watchlist)
        assertEquals("completed only; a null TMDB id is none", listOf(Media("Carrie", 2013, null, "tt1939659")), state.watchedMovies)
        assertEquals(setOf(1 to 2, 1 to 3), state.episodesWatched("The Walking Dead (2010)", null, null, null))
        val shows = requests("/simkl/sync/all-items/shows").single().path!!
        assertTrue(shows, "extended=full" in shows && "include_all_episodes=yes" in shows && "client_id=$simklId" in shows)

        // An empty library comes as null.
        routes["/simkl/sync/activities"] = answer("""{"all":"y","movies":{"all":"c"},"tv_shows":{"all":"d"}}""")
        routes["/simkl/sync/all-items/movies"] = answer("null")
        routes["/simkl/sync/all-items/shows"] = answer("null")
        trackers.pull(force = true)
        assertTrue(trackers.states.first().getValue(Tracker.SIMKL).watchlist.isEmpty())
    }

    @Test
    fun listsThatFailToLoadKeepTheOldOnes() = runBlocking {
        connected(Tracker.TRAKT)
        traktLists()
        trackers.pull(force = true)
        traktLists(watchedAt = "moved")
        routes["/trakt/sync/watched/shows"] = answer("""{"error":"server"}""", 503)
        trackers.pull(force = true)
        val state = trackers.states.first().getValue(Tracker.TRAKT)
        assertEquals("the lists from before stay, with their activity (asked again next time)", setOf(1 to 1, 1 to 2), state.episodesWatched("Breaking Bad", 2008, null, null))
        assertFalse("moved" in state.fingerprint)
    }

    @Test
    fun disconnectingEndsTheSignInAndForgetsTheLists() = runBlocking {
        connected(Tracker.TRAKT, access = "at")
        connected(Tracker.SIMKL, access = "simkl_at", refresh = "simkl_rt")
        traktLists()
        routes["/simkl/sync/activities"] = answer("""{"all":"x"}""")
        routes["/simkl/sync/all-items/"] = answer("null")
        trackers.pull(force = true)
        assertTrue(File(dir, "trakt.json").exists())
        routes["/auth/oauth/revoke"] = answer("{}")
        routes["/simkl/oauth2/revoke"] = answer("{}")
        trackers.disconnect(Tracker.TRAKT)
        val revoke = requests("/auth/oauth/revoke").single().json()
        assertEquals("at", revoke.getString("token"))
        assertEquals(traktId, revoke.getString("client_id"))
        assertNull(account(Tracker.TRAKT))
        assertFalse(File(dir, "trakt.json").exists())
        assertEquals(setOf(Tracker.SIMKL), trackers.states.first().keys)
        trackers.disconnect(Tracker.SIMKL)
        assertEquals("simkl_rt", requests("/simkl/oauth2/revoke").single().form()["token"])
        assertNull(account(Tracker.SIMKL))
        // Offline: forgotten all the same.
        connected(Tracker.TRAKT)
        server.shutdown()
        trackers.disconnect(Tracker.TRAKT)
        assertNull(account(Tracker.TRAKT))
    }

    @Test
    fun titlesMatchByIdFirstThenByNameAndYear() {
        val office = Media("The Office", 2005, 2316, "tt0386676", show = true)
        assertTrue(office.matches("EN - The Office (2005)", null, null, null))
        assertTrue("a year one off", office.matches("The Office", 2006, null, null))
        assertFalse("the British one", office.matches("The Office", 2001, null, null))
        assertTrue("by TMDB id, whatever the name", office.matches("Das Büro", null, 2316, null))
        assertFalse("another TMDB id is another title", office.matches("The Office", 2005, 999, null))
        assertTrue("by IMDb id", office.matches("x", null, null, "tt0386676"))
        assertTrue("no year on either side", Media("Heat", null).matches("Heat", null, null, null))
    }

    @Test
    fun whatWasFetchedSurvivesBeingSaved() {
        val state = TrackerState(
            "a|b", listOf(Media("Dune", 2021, 438631), Media("Charmed", 1998, show = true)), listOf(Media("Heat", 1995, null, "tt0113277")),
            listOf(Media("Breaking Bad", 2008, 1396, show = true) to setOf(TrackerState.code(1, 1), TrackerState.code(12, 345))),
        )
        assertEquals(state, TrackerState.decode(state.encode()))
        assertEquals(setOf(1 to 1, 12 to 345), state.episodesWatched("Breaking Bad", null, 1396, null))
    }

    @Test
    fun onlyActivityThatChangesTheListsCounts() {
        fun trakt(comments: String, watched: String) = Trackers.fingerprint(Tracker.TRAKT, JSONObject("""{"all":"$comments","comments":{"liked_at":"$comments"},"movies":{"watched_at":"$watched"}}"""))
        assertEquals(trakt("1", "w"), trakt("2", "w"))
        assertFalse(trakt("1", "w") == trakt("1", "v"))
        fun simkl(anime: String, shows: String) = Trackers.fingerprint(Tracker.SIMKL, JSONObject("""{"all":"x$anime","anime":{"all":"$anime"},"tv_shows":{"all":"$shows"}}"""))
        assertEquals(simkl("1", "s"), simkl("2", "s"))
        assertFalse(simkl("1", "s") == simkl("1", "t"))
    }
}

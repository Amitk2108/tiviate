package app.tiviate

import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer

/**
 * Local HTTP server for instrumented tests. Serves a small playlist whose channels all point at a
 * bundled HLS fixture (2 audio tracks + 1 subtitle track), plus a matching XMLTV guide.
 */
class FixtureServer {
    private val server = MockWebServer()
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets

    /** When true every stream answers 404, so tests can bring up the error card. */
    /** A WebDAV folder for sync (Settings → Sync → WebDAV): the synced setup, or null before the first sync. */
    @Volatile var davFile: String? = null
    /** What the made-up AI service was sent (the assistant's requests), newest last. */
    val aiRequests = java.util.concurrent.CopyOnWriteArrayList<org.json.JSONObject>()
    @Volatile var failStreams = false
    /** How often /rotating.m3u was loaded. */
    @Volatile private var rotated = 0

    /** When true the Xtream live links answer 404 too. */
    @Volatile var failLive = false

    /** When true the guide answers 404, so tests can deliver it later. */
    @Volatile var failGuide = false

    /** When true the Xtream account's status (max_connections) takes 3 s to answer. */
    @Volatile var slowAccount = false

    /**
     * When true the Xtream panel has a third live group, "Late Additions", whose only channel (Cobalt Movies) is in
     * Entertainment too: its category_ids lists both, the way newer panels put one stream in several groups.
     */
    @Volatile var extraLiveGroup = false

    /** How often a series' episodes were asked for (get_series_info). */
    val seriesInfoAsked = java.util.concurrent.atomic.AtomicInteger()

    /** Reports posted to the stand-in relay (/report), as sent. */
    val reports = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** The sync relay's stand-in (sync-relay/src/index.js): by the token's SHA-256, a version and the sealed setup (null once deleted). */
    val relay = HashMap<String, Pair<Int, ByteArray?>>()

    private fun syncRelay(request: RecordedRequest): MockResponse {
        val token = Regex("^Bearer ([A-Za-z0-9_-]{43})$").find(request.getHeader("Authorization").orEmpty())?.groupValues?.get(1)
            ?: return MockResponse().setResponseCode(401)
        val id = java.security.MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
        synchronized(relay) {
            val e = relay[id]
            return when (request.method) {
                "GET" -> when {
                    e == null -> MockResponse().setResponseCode(404)
                    e.second == null -> MockResponse().setResponseCode(410)
                    else -> MockResponse().setHeader("ETag", "\"${e.first}\"").setBody(Buffer().write(e.second!!))
                }
                "PUT" -> {
                    val body = request.body.readByteArray()
                    val ifMatch = request.getHeader("If-Match")
                    when {
                        e != null && e.second == null -> MockResponse().setResponseCode(410)
                        request.getHeader("If-None-Match") == "*" ->
                            if (e != null) MockResponse().setResponseCode(412) else { relay[id] = 1 to body; MockResponse().setHeader("ETag", "\"1\"") }
                        ifMatch == null -> MockResponse().setResponseCode(428)
                        e == null || ifMatch != "\"${e.first}\"" -> MockResponse().setResponseCode(412)
                        else -> { relay[id] = e.first + 1 to body; MockResponse().setHeader("ETag", "\"${e.first + 1}\"") }
                    }
                }
                "DELETE" -> { relay[id] = (e?.first ?: 0) + 1 to null; MockResponse().setResponseCode(204) }
                else -> MockResponse().setResponseCode(405)
            }
        }
    }

    /** One-time link codes on the relay's stand-in (sync-relay's /v1/link): by the token's SHA-256, the sealed sync code, handed out once. */
    val links = HashMap<String, ByteArray>()

    private fun linkRelay(request: RecordedRequest): MockResponse {
        val token = Regex("^Bearer ([A-Za-z0-9_-]{43})$").find(request.getHeader("Authorization").orEmpty())?.groupValues?.get(1)
            ?: return MockResponse().setResponseCode(401)
        val id = java.security.MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
        synchronized(links) {
            return when (request.method) {
                "PUT" -> if (id in links) MockResponse().setResponseCode(409) else { links[id] = request.body.readByteArray(); MockResponse().setResponseCode(201) }
                "GET" -> links.remove(id)?.let { MockResponse().setBody(Buffer().write(it)) } ?: MockResponse().setResponseCode(404)
                "DELETE" -> { links.remove(id); MockResponse().setResponseCode(204) }
                else -> MockResponse().setResponseCode(405)
            }
        }
    }

    /** Gemini's OpenAI-style service (/gemini/v1) for a retired model (reports 417, 423-428): the models that answer; the others say they are gone. */
    @Volatile var geminiWorking: Set<String> = setOf("models/gemini-3.5-flash-lite")
    /** The models the Gemini stand-in was asked with, in order. */
    val geminiAsked = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun gemini(request: RecordedRequest, path: String): MockResponse {
        if (path.endsWith("/models")) return MockResponse().setBody(
            """{"data":[{"id":"models/gemini-2.5-flash"},{"id":"models/gemini-2.5-pro"},{"id":"models/gemini-3.5-flash-lite"},{"id":"models/gemini-3.8-flash"}]}""",
        )
        val model = org.json.JSONObject(request.body.readUtf8()).getString("model")
        geminiAsked += model
        return if (model in geminiWorking) {
            MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Hello from the new model."}}]}""")
        } else {
            MockResponse().setResponseCode(404).setBody(
                """{"error":{"message":"This model $model is no longer available to new users. Please update your code to use models/gemini-3.5-flash-lite for the latest features and improvements."}}""",
            )
        }
    }

    /** How often IntroDB's stand-in (/introdb/segments) was asked: nothing goes to it while the setting is off. */
    val introDbRequests = java.util.concurrent.atomic.AtomicInteger()

    /** ESPN's standings (/standings/<league>/standings): the Premier League's top two, Arsenal (359) first. */
    private fun standings(): String {
        fun team(id: String, name: String, rank: Int, points: Int) =
            """{"team":{"id":"$id","displayName":"$name","shortDisplayName":"$name"},"stats":[{"name":"rank","value":$rank,"displayValue":"$rank"},""" +
                """{"name":"gamesPlayed","displayValue":"13"},{"name":"wins","displayValue":"${points / 3}"},{"name":"ties","abbreviation":"D","displayValue":"${points % 3}"},""" +
                """{"name":"losses","displayValue":"1"},{"name":"points","value":$points,"displayValue":"$points"}]}"""
        return """{"name":"English Premier League","standings":{"entries":[${team("359", "Arsenal", 1, 30)},${team("363", "Chelsea", 2, 25)}]}}"""
    }

    /** [port] 0 picks a free one; a fixed one gives two devices the same playlist links (LiveSyncCheck). */
    fun start(port: Int = 0): FixtureServer {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                val query = request.requestUrl?.queryParameter("action")
                val vodId = request.requestUrl?.queryParameter("vod_id")?.toLongOrNull()
                val seriesId = request.requestUrl?.queryParameter("series_id")?.toLongOrNull()
                return when {
                    path == "/portal.php" -> stalker(request)
                    path == "/v1/sync" -> syncRelay(request)
                    path == "/v1/link" -> linkRelay(request)
                    path.startsWith("/gemini/v1/") -> gemini(request, path)
                    path == "/introdb/segments" -> {
                        introDbRequests.incrementAndGet()
                        MockResponse().setBody("""{"intro":{"start_ms":0,"end_ms":11500},"recap":null,"outro":null}""")
                    }
                    path == "/standings/soccer/eng.1/standings" -> MockResponse().setBody(standings())
                    // The report relay (report-relay/): it files the report and answers with its number.
                    path == "/report" && request.method == "POST" -> { reports += request.body.readUtf8(); MockResponse().setBody("""{"number":7}""") }
                    path == "/player_api.php" && query == "get_live_categories" ->
                        MockResponse().setBody("""[{"category_id":"1","category_name":"News & Sports"},{"category_id":"2","category_name":"Entertainment"}""" +
                            (if (extraLiveGroup) """,{"category_id":"3","category_name":"Late Additions"}]""" else "]"))
                    path == "/player_api.php" && query == "get_live_streams" -> MockResponse().setBody(xtreamStreams())
                    // Movies & Series, all on the bundled test stream: "Test Film" and "Test Show" first, then open films by the
                    // Blender Foundation (CC-BY) as a realistic library: backdrops, trailers, episode pictures, a very long series.
                    path == "/player_api.php" && query == "get_vod_categories" ->
                        MockResponse().setBody("""[{"category_id":"10","category_name":"Films"},{"category_id":"11","category_name":"Open Films"},{"category_id":"12","category_name":"Shorts"}]""")
                    path == "/player_api.php" && query == "get_vod_streams" -> MockResponse().setBody(vodStreams())
                    path == "/player_api.php" && query == "get_vod_info" -> MockResponse().setBody(vodInfo(vodId ?: 0))
                    path == "/player_api.php" && query == "get_series_categories" ->
                        MockResponse().setBody("""[{"category_id":"20","category_name":"Shows"},{"category_id":"21","category_name":"Animation"}]""")
                    path == "/player_api.php" && query == "get_series" -> MockResponse().setBody(seriesList())
                    path == "/player_api.php" && query == "get_series_info" -> { seriesInfoAsked.incrementAndGet(); MockResponse().setBody(seriesInfo(seriesId ?: 0)) }
                    path.startsWith("/tmdb/3/") || path.startsWith("/omdb/") || path.startsWith("/os/api/v1/") -> online(request, path)
                    path.startsWith("/espn/") -> espn(path)
                    path.startsWith("/ai/v1/") -> ai(request, path)
                    path.startsWith("/img/") -> MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(image(path)))
                    path == "/player_api.php" -> MockResponse().setBody(
                        """{"user_info":{"auth":1,"status":"Active","exp_date":"1924992000","max_connections":"2","active_cons":"0","allowed_output_formats":["m3u8"]}}""",
                    ).apply { if (slowAccount) setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS) }
                    path == "/xmltv.php" -> MockResponse().setBody(guide())
                    failLive && path.startsWith("/live/") -> MockResponse().setResponseCode(404)
                    path.startsWith("/live/u/p/") || path.startsWith("/movie/u/p/") || path.startsWith("/series/u/p/") -> {
                        val rest = path.substringAfter("/u/p/")
                        if (rest.matches(Regex("""\d+\.m3u8"""))) asset("fixture/hls/master.m3u8") else asset("fixture/hls/$rest")
                    }
                    path == "/dav/tiviate-sync.json" && request.method == "PUT" -> { davFile = request.body.readUtf8(); MockResponse().setResponseCode(201) }
                    path == "/dav/tiviate-sync.json" -> davFile?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404)
                    path == "/list.m3u" -> MockResponse().setBody(playlist())
                    // The same channels at other links: a second provider's copy (Sources leaves out the very same link).
                    path == "/list2.m3u" -> MockResponse().setBody(playlist(copy = "&copy=2"))
                    // PR #27: one channel listed twice (two links, a multi-source list), then another channel.
                    // Reddit (Mi Box S): a plain MPEG-TS stream that doesn't state its frame rate (no master playlist).
                    path == "/ts.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",TS Channel\n${url("/hls/video/index.m3u8")}\n")
                    // Rewind live TV (0.7.4): a plain live MPEG-TS channel (12 s of the test video per connection).
                    // 1.6.1: two plain TS channels, one to leave for the other.
                    path == "/livets2.m3u" -> MockResponse().setBody(
                        "#EXTM3U\n#EXTINF:-1 group-title=\"News\",Live One\n${url("/live/plain/1.ts")}\n#EXTINF:-1 group-title=\"News\",Live Two\n${url("/live/plain/2.ts")}\n",
                    )
                    // Reddit (pruebasa): one list with a channel, a film and a series of two episodes.
                    path == "/m3ufilms.m3u" -> MockResponse().setBody(
                        "#EXTM3U\n#EXTINF:-1 group-title=\"News\",News\n${url("/live/plain/1.ts")}\n" +
                            "#EXTINF:-1 group-title=\"Films\",Harbour (2019)\n${url("/movie/u/p/501.m3u8")}\n" +
                            "#EXTINF:-1 group-title=\"Shows\",Test Show S01E01 Pilot\n${url("/series/u/p/701.m3u8")}\n" +
                            "#EXTINF:-1 group-title=\"Shows\",Test Show S01E02 Second\n${url("/series/u/p/702.m3u8")}\n",
                    )
                    // Reports 642, 680, 709: from a Full HD channel to one with a smaller picture.
                    path == "/twosizes.m3u" -> MockResponse().setBody(
                        "#EXTM3U\n#EXTINF:-1 group-title=\"News\",Large\n${url("/live/fhd/1.ts")}\n#EXTINF:-1 group-title=\"News\",Small\n${url("/live/plain/1.ts")}\n",
                    )
                    // Report 634, discussion #208: a decoder that gives an interlaced picture as two, both with the same time.
                    path == "/pairs.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",Pairs\n${url("/live/pairs/1.ts")}\n")
                    path == "/live/pairs/1.ts" -> MockResponse().setHeader("Content-Type", "video/mp2t").setChunkedBody(
                        okio.Buffer().apply { (0..2).forEach { write(inPairs(assets.open("fixture/hls/video/seg0$it.ts").use { s -> s.readBytes() })) } }, 64 * 1024,
                    )
                    path == "/livets.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",Live TS\n${url("/live/plain/1.ts")}\n")
                    // GitHub #150: the same live channel with a guide, for the info bar's programme line next to the seek bar.
                    path == "/livetsguide.m3u" -> MockResponse().setBody("#EXTM3U url-tvg=\"${url("/epg.xml")}\"\n#EXTINF:-1 tvg-id=\"ch0\" group-title=\"News\",Live TS\n${url("/live/plain/1.ts")}\n")
                    // GitHub #238: parts of 1 s in a list that says 4 s for each.
                    path == "/short/index.m3u8" -> MockResponse().setBody(
                        "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n" + (0 until 30).joinToString("") { "#EXTINF:4.0,\n$it.ts\n" } + "#EXT-X-ENDLIST\n",
                    )
                    // GitHub #240: a list whose links expire: the first one it gave is dead, every later list has one that plays.
                    path == "/rotating.m3u" -> MockResponse().setBody(
                        "#EXTM3U\n#EXTINF:-1 group-title=\"News\",Rotating\n" + url(if (rotated++ == 0) "/expired/index.m3u8" else "/hls/video/index.m3u8") + "\n",
                    )
                    // PR #239: two live channels whose lists go back 30 minutes, without an archive, and programmes of 10 minutes.
                    path == "/window.m3u" -> MockResponse().setBody("#EXTM3U url-tvg=\"${url("/window.xml")}\"\n" +
                        (1..2).joinToString("") { "#EXTINF:-1 tvg-id=\"w$it\" group-title=\"News\",Window $it\n${url("/longwin/$it/stream.m3u8")}\n" })
                    path == "/window.xml" -> MockResponse().setBody(windowGuide())
                    path.startsWith("/longwin/") -> if (path.endsWith(".m3u8")) MockResponse().setBody(liveWindow(parts = 450)) else asset("fixture/hls/video/" + path.substringAfterLast('/'))
                    // Report 874: the sound's times lie a minute behind the picture's; sent at the speed of a live channel.
                    path == "/behind.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",Behind\n${url("/live/behind/1.ts")}\n")
                    path == "/live/behind/1.ts" -> MockResponse().setHeader("Content-Type", "video/mp2t")
                        .setBody(okio.Buffer().apply { write(assets.open("fixture/behind/behind.ts").use { it.readBytes() }) })
                        .throttleBody(24 * 1024, 1, java.util.concurrent.TimeUnit.SECONDS)
                    path.startsWith("/short/") -> {
                        val (size, from) = assets.open("fixture/short/index.m3u8").bufferedReader().use { it.readLines() }.filter { it.startsWith("#EXT-X-BYTERANGE:") }
                            .get(path.substringAfterLast('/').substringBefore('.').toInt()).substringAfter(':').split('@').map(String::toInt)
                        MockResponse().setHeader("Content-Type", "video/mp2t")
                            .setBody(okio.Buffer().write(assets.open("fixture/short/parts.ts").use { it.readBytes() }, from, size))
                    }
                    // GitHub #174 (Phoenix TV): a ".php" link whose server sends a page asking for its app to an "ExoPlayerLib" User-Agent.
                    path == "/agent.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",Agent Check\n${url("/agent/live.php")}\n")
                    path == "/agent/live.php" && request.getHeader("User-Agent").orEmpty().contains("ExoPlayerLib") ->
                        MockResponse().setHeader("Content-Type", "text/html").setBody("<html><body>Download our app to watch.</body></html>")
                    path == "/agent/live.php" -> MockResponse().setHeader("Content-Type", "video/mp2t").setChunkedBody(
                        okio.Buffer().apply { (0..2).forEach { write(assets.open("fixture/hls/video/seg0$it.ts").use { s -> s.readBytes() }) } }, 64 * 1024,
                    )
                    // Reddit (Cool_Preference4053): a live MPEG-TS channel with two audio languages (English, German), 12 s.
                    // Raima (TOX3): an HLS playlist that names only the video codec, while its segments also carry sound.
                    path == "/videocodec.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",Codec Only Video\n${url("/vo/master.m3u8")}\n")
                    path == "/vo/master.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS=\"avc1.42c01e\"\nmedia.m3u8\n")
                    path == "/vo/media.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:12\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:12.0,\nseg.ts\n#EXT-X-ENDLIST\n")
                    path == "/vo/seg.ts" -> MockResponse().setHeader("Content-Type", "video/mp2t").setBody(okio.Buffer().apply { write(assets.open("fixture/live/two-audio.ts").use { s -> s.readBytes() }) })
                    path == "/twoaudio.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",Two Audio\n${url("/live/two/1.ts")}\n")
                    // GitHub #88: a Full HD (1080i) H.264 channel whose sound is MPEG Layer 2, with an AC3 track too.
                    path == "/fhdmp2.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",FHD MP2\n${url("/live/fhd/1.ts")}\n")
                    path == "/live/fhd/1.ts" -> MockResponse().setHeader("Content-Type", "video/mp2t").setChunkedBody(
                        okio.Buffer().apply { write(assets.open("fixture/live/fhd-mp2.ts").use { s -> s.readBytes() }) }, 64 * 1024,
                    )
                    // Report #234 (gilvicentefc): a Full HD live channel at a link without an extension, from a server that gives the live
                    // stream a made-up length and answers any Range with the live stream from its start.
                    path == "/madeup.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"News\",FHD Live\n${url("/live/madeup/1203")}\n")
                    path == "/live/madeup/1203" -> {
                        liveRanges += request.getHeader("Range") ?: "none"
                        MockResponse().setHeader("Content-Type", "video/mp2t")
                            .setBody(okio.Buffer().apply { write(assets.open("fixture/live/fhd-mp2.ts").use { s -> s.readBytes() }) })
                            .setHeader("Content-Length", "2147483647")
                    }
                    path == "/live/two/1.ts" -> MockResponse().setHeader("Content-Type", "video/mp2t").setChunkedBody(
                        okio.Buffer().apply { write(assets.open("fixture/live/two-audio.ts").use { s -> s.readBytes() }) }, 64 * 1024,
                    )
                    // Discussion #180: the same channel at about its own speed (12 s of video in about 12 s), as a live recording gets it.
                    path == "/live/slow/1.ts" -> MockResponse().setHeader("Content-Type", "video/mp2t").setChunkedBody(
                        okio.Buffer().apply { (0..2).forEach { write(assets.open("fixture/hls/video/seg0$it.ts").use { s -> s.readBytes() }) } }, 16 * 1024,
                    ).throttleBody(36 * 1024, 1, java.util.concurrent.TimeUnit.SECONDS)
                    // Chunked, with no length, as a live channel arrives (a known length would make it a seekable file).
                    path.startsWith("/live/plain/") && path.endsWith(".ts") -> MockResponse().setHeader("Content-Type", "video/mp2t").setChunkedBody(
                        okio.Buffer().apply { (0..2).forEach { write(assets.open("fixture/hls/video/seg0$it.ts").use { s -> s.readBytes() }) } }, 64 * 1024,
                    )
                    path == "/repeats.m3u" -> MockResponse().setBody(
                        "#EXTM3U\n" +
                            "#EXTINF:-1 tvg-id=\"news.one\" group-title=\"News\",News One\n${url("/hls/master.m3u8")}?src=1\n" +
                            "#EXTINF:-1 tvg-id=\"news.one\" group-title=\"News\",News One\n${url("/hls/master.m3u8")}?src=2\n" +
                            "#EXTINF:-1 group-title=\"News\",Sport Two\n${url("/hls/master.m3u8")}?src=3\n",
                    )
                    // The same list as an Xtream panel's M3U link (…/get.php?username=u&password=p): Movies & Series come from player_api.php.
                    path == "/get.php" -> MockResponse().setBody(playlist())
                    // GitHub issue #4: the reporter's playlist line (Cyrillic, no tvg-id), on a server that answers the
                    // archive- and index- links with a page instead of an error code, as theirs does.
                    path == "/flussonic.m3u" -> MockResponse().setBody(
                        "#EXTM3U url-tvg=\"${url("/ru-epg.xml")}\"\n" +
                            "#EXTINF:0 catchup=\"flussonic\" catchup-days=\"3\" tvg-name=\"НТВ HD\" group-title=\"Россия\",НТВ HD\n" +
                            "${url("/channel/n595c8c2e/index.m3u8")}?q=a\n",
                    )
                    // GitHub issue #16: an EDEM-style line (tvg-rec only, /iptv/<token>/<id>/index.m3u8). Its archive (?utc=…) is a
                    // growing list from the programme's start up to now, which a player reads as live.
                    path == "/edem.m3u" -> MockResponse().setBody(
                        "#EXTM3U url-tvg=\"${url("/ru-epg.xml")}\"\n#EXTINF:0 tvg-rec=\"3\",Первый канал HD\n#EXTGRP:Общие\n" +
                            "${url("/iptv/T0K3N/101/index.m3u8")}\n",
                    )
                    path == "/iptv/T0K3N/101/index.m3u8" ->
                        if (request.requestUrl?.queryParameter("utc") == null) asset("fixture/hls/video/index.m3u8")
                        else MockResponse().setBody(
                            "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:EVENT\n" +
                                // From the programme's start up to now, as EDEM's list is. The three test segments repeat,
                                // their clock starting over each time: marked, as HLS wants.
                                (0 until edemSegments(request.requestUrl?.queryParameter("utc"))).joinToString("") { (if (it > 0) "#EXT-X-DISCONTINUITY\n" else "") + "#EXTINF:4.000000,\nseg0${it % 3}.ts\n" },
                        )
                    path.startsWith("/iptv/T0K3N/101/seg") -> asset("fixture/hls/video/" + path.substringAfterLast('/'))
                    // Report 325 (RWKomov): this server's ?utc= answer is a short live-style list, a timeshift that slides on from
                    // where it was asked to start, so only its last seconds can be reached: a jump further needs a new ?utc=.
                    path == "/edem325.m3u" -> MockResponse().setBody(
                        "#EXTM3U url-tvg=\"${url("/ru-epg.xml")}\"\n#EXTINF:0 tvg-rec=\"3\" tvg-name=\"НТВ HD\" group-title=\"Россия\",НТВ HD\n" +
                            "${url("/iptv/T0K325/77/index.m3u8")}\n",
                    )
                    path == "/iptv/T0K325/77/index.m3u8" -> {
                        val utc = request.requestUrl?.queryParameter("utc")
                        if (utc != null) archiveRequests += "utc=$utc"
                        MockResponse().setBody(liveWindow(if (utc != null) "a-" else ""))
                    }
                    path.startsWith("/iptv/T0K325/77/") && path.endsWith(".ts") -> asset("fixture/hls/video/" + path.substringAfterLast('/').removePrefix("a-"))
                    // GitHub #31 (Markíza): a server that ignores an archive's query and always answers with its live window.
                    path == "/ignores.m3u" -> MockResponse().setBody(
                        "#EXTM3U url-tvg=\"${url("/ru-epg.xml")}\"\n#EXTINF:0 tvg-rec=\"3\",Первый канал HD\n${url("/livewin/1/stream.m3u8")}\n",
                    )
                    path == "/livewin/1/stream.m3u8" -> MockResponse().setBody(liveWindow())
                    path.startsWith("/livewin/1/seg") -> asset("fixture/hls/video/" + path.substringAfterLast('/'))
                    // TOX3 reports (Go3 Sport HD): a live channel whose sound comes as separate audio lists, one per language.
                    path == "/sepaudio.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1 group-title=\"Sports\",Go Sport HD\n${url("/sep/master.m3u8")}\n")
                    path == "/sep/master.m3u8" -> MockResponse().setBody(
                        "#EXTM3U\n#EXT-X-VERSION:4\n" +
                            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",LANGUAGE=\"en\",NAME=\"English\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio_en.m3u8\"\n" +
                            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",LANGUAGE=\"de\",NAME=\"Deutsch\",DEFAULT=NO,AUTOSELECT=YES,URI=\"audio_de.m3u8\"\n" +
                            "#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x180,CODECS=\"avc1.42c01e,mp4a.40.2\",AUDIO=\"aud\"\nvideo.m3u8\n",
                    )
                    path.matches(Regex("""/sep/(video|audio_en|audio_de)\.m3u8""")) -> MockResponse().setBody(liveWindow(path.substringAfterLast('/').substringBefore('.') + "/"))
                    path.matches(Regex("""/sep/(video|audio_en|audio_de)/seg0[0-2]\.ts""")) -> asset("fixture/hls/" + path.removePrefix("/sep/"))
                    path == "/ru-epg.xml" -> MockResponse().setBody(guide(listOf("perviy" to "Первый канал HD", "ntv" to "НТВ")))
                    // GitHub #105 (iLook): archive-…m3u8 answers with a list of the programme's length whose pieces never come;
                    // index-… is unknown; timeshift_abs-… plays. Tiviate must move on from the list that never starts.
                    // GitHub #105: an Xtream archive (/timeshift/…/77.ts) arrives chunked, with no length, so it can't seek:
                    // Media3 sends a jump in it back to the start. Tiviate must reopen it from the new place.
                    path == "/xtarch.m3u" -> MockResponse().setBody(
                        "#EXTM3U url-tvg=\"${url("/ru-epg.xml")}\"\n" +
                            "#EXTINF:0 catchup=\"xc\" catchup-days=\"3\" tvg-name=\"НТВ HD\" group-title=\"Россия\",НТВ HD\n" +
                            "${url("/live/ux/px/77.ts")}\n",
                    )
                    path == "/live/ux/px/77.ts" || path.matches(Regex("""/timeshift/ux/px/\d+/[\d:-]+/77\.ts""")) -> {
                        if (path.startsWith("/timeshift/")) archiveRequests += path
                        MockResponse().setHeader("Content-Type", "video/mp2t").setChunkedBody(
                            okio.Buffer().apply { (0..2).forEach { write(assets.open("fixture/hls/video/seg0$it.ts").use { s -> s.readBytes() }) } }, 64 * 1024,
                        )
                    }
                    path == "/stallarch.m3u" -> MockResponse().setBody(
                        "#EXTM3U url-tvg=\"${url("/ru-epg.xml")}\"\n" +
                            "#EXTINF:0 catchup=\"flussonic\" catchup-days=\"3\" tvg-name=\"НТВ HD\" group-title=\"Россия\",НТВ HD\n" +
                            "${url("/channel/stall1/index.m3u8")}\n",
                    )
                    path.matches(Regex("""/channel/stall1/(index|timeshift_abs-\d+)\.m3u8""")) -> asset("fixture/hls/master.m3u8")
                    path.matches(Regex("""/channel/stall1/archive-\d+-\d+\.m3u8""")) -> MockResponse().setBody(
                        "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n" +
                            (0 until (path.substringAfterLast('-').substringBefore('.').toIntOrNull() ?: 1800) / 4).joinToString("") { "#EXTINF:4.000000,\nhang/seg$it.ts\n" } +
                            "#EXT-X-ENDLIST\n",
                    )
                    path.startsWith("/channel/stall1/hang/") -> MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE)
                    path.matches(Regex("""/channel/stall1/index-\d+-\d+\.m3u8""")) -> MockResponse().setResponseCode(404)
                    path.startsWith("/channel/stall1/") -> asset("fixture/hls/" + path.removePrefix("/channel/stall1/"))
                    path.matches(Regex("""/channel/n595c8c2e/(index|timeshift_abs-\d+)\.m3u8""")) -> asset("fixture/hls/master.m3u8")
                    path.matches(Regex("""/channel/n595c8c2e/(archive|index)-\d+-\d+\.m3u8""")) ->
                        MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody("<h1>Forbidden</h1>")
                    path.startsWith("/channel/n595c8c2e/") -> asset("fixture/hls/" + path.removePrefix("/channel/n595c8c2e/"))
                    // DRM: a ClearKey-protected DASH stream (12 s), named only as "ClearKey" in its manifest.
                    path == "/drm.m3u" -> MockResponse().setBody(drmPlaylist())
                    // ClearKey from a licence server that answers in a playlist player's format (0.9.5): plain "kid:key" hex,
                    // or {"kid":"key"} to a GET only; Android's ClearKey takes neither as it comes.
                    path == "/ckhex.m3u" || path == "/ckget.m3u" -> MockResponse().setBody(
                        "#EXTM3U\n#EXTINF:-1,Key Server\n#KODIPROP:inputstream.adaptive.license_type=clearkey\n" +
                            "#KODIPROP:inputstream.adaptive.license_key=${url(if (path == "/ckhex.m3u") "/keys/hex" else "/keys/getonly")}\n" +
                            "#KODIPROP:inputstream.adaptive.manifest_type=mpd\n${url("/drm/manifest")}\n",
                    )
                    path == "/keys/hex" -> { keyRequests += request.method.orEmpty(); MockResponse().setBody("$DRM_KID:$DRM_KEY") }
                    path == "/keys/getonly" -> {
                        keyRequests += request.method.orEmpty()
                        if (request.method == "GET") MockResponse().setBody("{\"$DRM_KID\":\"$DRM_KEY\"}") else MockResponse().setResponseCode(405)
                    }
                    // Request headers from the playlist (0.9.5): each stream is served only with its cookie. h1 names it in
                    // #EXTHTTP, h2 after the link's "|", and h3's comes from the server itself, set as the playlist loads.
                    path == "/h1.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1,Cookie Box\n#EXTHTTP:{\"cookie\":\"x=1\"}\n${url("/guard-x/master.m3u8")}\n")
                    path == "/h2.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1,Pipe Box\n${url("/guard-y/master.m3u8")}|Cookie=y%3D2&User-Agent=Pipe%20Agent\n")
                    path == "/h3.m3u" -> MockResponse().setHeader("Set-Cookie", "s=3; Path=/").setBody("#EXTM3U\n#EXTINF:-1,Session Box\n${url("/guard-s/master.m3u8")}\n")
                    path.startsWith("/guard-") -> {
                        val need = mapOf("x" to "x=1", "y" to "y=2", "s" to "s=3")[path.removePrefix("/guard-").substringBefore('/')]
                        val ok = need != null && request.getHeader("Cookie").orEmpty().split(';').any { it.trim() == need }
                        guarded += path.split('/')[1] + if (ok) "" else " (refused)"
                        if (ok) asset("fixture/hls/" + path.substringAfter('/', "").substringAfter('/')) else MockResponse().setResponseCode(403)
                    }
                    // Jio through a playlist proxy (an email, 16 Dec): the proxy redirects to the CDN's manifest with a token,
                    // and the CDN serves the manifest and its relative segments only with that token (403 otherwise).
                    path == "/jio.m3u" -> MockResponse().setBody(
                        "#EXTM3U\n#EXTINF:-1 tvg-id=\"1132\" group-title=\"Entertainment\",Star Plus HD\n" +
                            "#KODIPROP:inputstream.adaptive.license_type=clearkey\n#KODIPROP:inputstream.adaptive.license_key=$DRM_KID:$DRM_KEY\n" +
                            "#EXTVLCOPT:http-user-agent=plaYtv/7.1.3 (Linux;Android 13)\n${url("/jioproxy/jtv9.mpd")}?id=1132\n",
                    )
                    path == "/jioproxy/jtv9.mpd" -> MockResponse().setResponseCode(302).setHeader("Location", "/cdn/WDVLive/index.mpd?__hdnea__=st~exp~hmac")
                    path.startsWith("/cdn/WDVLive/") -> {
                        val token = request.requestUrl?.queryParameter("__hdnea__") == "st~exp~hmac"
                        jioRequests += path.substringAfterLast('/') + if (token) "" else " (no token)"
                        when {
                            !token -> MockResponse().setResponseCode(403)
                            path.endsWith("/index.mpd") -> asset("fixture/drm/manifest.mpd")
                            else -> asset("fixture/drm/" + path.substringAfterLast('/'))
                        }
                    }
                    path == "/drm/manifest" -> asset("fixture/drm/manifest.mpd")
                    path.startsWith("/drm/") -> asset("fixture" + path)
                    path == "/big.m3u" -> MockResponse().setBody(bigPlaylist())
                    path == "/bigguide.m3u" -> MockResponse().setBody(bigPlaylist(guide = true))
                    // As the Fire TV reports' channels: live MPEG-TS links (2923.ts), not HLS.
                    path == "/bigts.m3u" -> MockResponse().setBody(bigPlaylist(guide = true, ts = true))
                    path == "/bigguide.xml" -> MockResponse().setBody(guide((1..BIG_COUNT).map { "b$it" to "Big $it" }, programmes = BIG_GUIDE_PROGRAMMES))
                    // A guide that names its channel and has no programme for it.
                    path == "/namesonly.m3u" -> MockResponse().setBody("#EXTM3U url-tvg=\"${url("/namesonly.xml")}\"\n#EXTINF:-1 tvg-id=\"ch0\" group-title=\"News\",Live TS\n${url("/live/plain/1.ts")}\n")
                    path == "/namesonly.xml" -> MockResponse().setBody(guide(listOf("ch0" to "Live TS"), programmes = 0))
                    path == "/epg.xml" -> if (failGuide) MockResponse().setResponseCode(404) else MockResponse().setBody(guide())
                    path.startsWith("/hls/") -> if (failStreams) MockResponse().setResponseCode(404) else asset("fixture" + path)
                    // A Stalker stream server that only serves MAG boxes (Reddit, r/Tiviate: "channels load but won't play").
                    path.startsWith("/mag/hls/") -> when {
                        request.getHeader("User-Agent")?.contains("MAG200") != true -> MockResponse().setResponseCode(403)
                        // Reports #135 #136: the link create_link gave reset every connection without the box's MAC cookie.
                        path.startsWith("/mag/hls/master.m3u8") && request.getHeader("Cookie")?.contains("mac=") != true ->
                            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START)
                        else -> asset("fixture" + path.removePrefix("/mag"))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start(port)
        return this
    }

    fun url(path: String): String = server.url(path).toString()

    private fun vodStreams() = listOf(
        """{"stream_id":501,"name":"Test Film","category_id":"10","container_extension":"m3u8","stream_icon":""}""",
        film(511, "Big Buck Bunny", 11, 1_704_067_200, "6.4"),
        film(512, "Sintel", 11, 1_709_251_200, "7.4"),
        film(513, "Tears of Steel", 11, 1_717_200_000, "6.1"),
        film(514, "Elephants Dream", 12, 1_672_531_200, "6.5"),
    ).joinToString(",", "[", "]")

    private fun film(id: Int, name: String, category: Int, added: Long, rating: String) =
        """{"stream_id":$id,"name":"$name","category_id":"$category","container_extension":"m3u8","stream_icon":"${url("/img/poster_$id.png")}","added":"$added","rating":"$rating"}"""

    /** The film's details; 514 has neither backdrop nor trailer (a provider that sends none). */
    private fun vodInfo(id: Long): String = when (id) {
        511L -> filmInfo("A big, gentle rabbit gets even with three forest bullies.", "Animation, Comedy", "2008-04-10", 596, "YE7VzlLtp-4", "Sacha Goedegebure", "Frank, Rinky, Gimera", "bbb")
        512L -> filmInfo("A young woman searches a harsh land for the baby dragon she raised.", "Animation, Fantasy", "2010-09-27", 888, "eRsGyueVLvQ", "Colin Levy", "Halina Reijn, Thom Hoffman", "sintel")
        513L -> filmInfo("Scientists in a future Amsterdam try to save the world from robots.", "Science Fiction", "2012-09-26", 734, "R6MlUcmOul8", "Ian Hubert", "Derek de Lint, Sergio Hasselbaink", "tos")
        514L -> """{"info":{"plot":"Two men wander through an endless machine.","genre":"Animation","releasedate":"2006-03-24","duration_secs":654}}"""
        else -> """{"info":{"plot":"A short test film.","genre":"Drama","duration_secs":12}}"""
    }

    private fun filmInfo(plot: String, genre: String, date: String, secs: Int, trailer: String, director: String, cast: String, art: String) =
        """{"info":{"plot":"$plot","genre":"$genre","releasedate":"$date","duration_secs":$secs,"youtube_trailer":"$trailer",""" +
            """"director":"$director","cast":"$cast","backdrop_path":["${url("/img/back_$art.png")}"]}}"""

    private fun seriesList() = listOf(
        """{"series_id":9,"name":"Test Show","category_id":"20","plot":"A test show."}""",
        """{"series_id":21,"name":"Agent 327","category_id":"21","plot":"A secret agent on missions across Europe.","cover":"${url("/img/poster_s21.png")}",""" +
            """"genre":"Animation, Action","releaseDate":"2017-05-15","rating":"8","cast":"Agent 327, Boris","director":"Colin Levy",""" +
            """"backdrop_path":["${url("/img/back_agent.png")}"],"youtube_trailer":"mN0zPOpADL4","last_modified":"$SERIES_UPDATED"}""",
        """{"series_id":22,"name":"Long Show","category_id":"20","plot":"It goes on and on.","genre":"Drama","cover":"${url("/img/poster_s22.png")}"}""",
    ).joinToString(",", "[", "]")

    private fun seriesInfo(id: Long): String = when (id) {
        21L -> """{"info":{"plot":"A secret agent on missions across Europe."},"episodes":{""" +
            """"1":[${episode(2101, 1, 1, "The Barbershop", "A hidden lab under a barbershop.", "2017-05-15")},""" +
            """${episode(2102, 1, 2, "Operation Lisbon", "A chase through Lisbon's old town.", "2017-06-01")},""" +
            """${episode(2103, 1, 3, "Double Agent", "Nobody is who they seem.", "2017-06-15")},""" +
            // Listed twice, as some providers do (report #251): shown once.
            """${episode(2103, 1, 3, "Double Agent", "Nobody is who they seem.", "2017-06-15")}],""" +
            """"2":[${episode(2201, 2, 1, "Return of Boris", "An old enemy comes back.", "2018-05-01")},""" +
            """${episode(2202, 2, 2, "Final Mission", "Everything ends in Venice.", "2018-05-15")}]}}"""
        // 25 seasons of 40 episodes: very long series.
        22L -> (1..25).joinToString(",", """{"info":{"plot":"It goes on and on."},"episodes":{""", "}}") { s ->
            (1..40).joinToString(",", "\"$s\":[", "]") { e -> """{"id":"${22_000 + s * 100 + e}","episode_num":$e,"season":$s,"title":"Part $e","container_extension":"m3u8"}""" }
        }
        else -> """{"info":{"plot":"A test show."},"episodes":{"1":[{"id":"701","episode_num":1,"title":"Pilot","container_extension":"m3u8"},""" +
            """{"id":"702","episode_num":2,"title":"Second","container_extension":"m3u8"}]}}"""
    }

    private fun episode(id: Int, season: Int, number: Int, title: String, plot: String, date: String) =
        """{"id":"$id","episode_num":$number,"season":$season,"title":"$title","container_extension":"m3u8",""" +
            """"info":{"movie_image":"${url("/img/ep_$id.png")}","plot":"$plot","air_date":"$date","duration_secs":${600 + number}}}"""

    /** How often the online services were asked (tests check that nothing is sent without a key). */
    val onlineRequests = java.util.concurrent.atomic.AtomicInteger()

    private fun online(request: RecordedRequest, path: String): MockResponse {
        onlineRequests.incrementAndGet()
        if (path == "/os/api/v1/file.srt") return MockResponse().setHeader("Content-Type", "application/x-subrip").setBody(
            "1\n00:00:00,500 --> 00:00:04,000\nHello from the internet\n\n2\n00:00:04,500 --> 00:00:08,000\nSecond line\n\n3\n00:00:08,500 --> 00:00:11,000\nThe end\n",
        )
        val u = request.requestUrl!!
        val key = u.queryParameter("api_key") ?: u.queryParameter("apikey") ?: request.getHeader("Api-Key")
        if (key != "good-key") return MockResponse().setResponseCode(401).setBody("""{"status_message":"Invalid API key","Error":"Invalid API key!"}""")
        val query = u.queryParameter("query").orEmpty()
        fun json(s: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(s)
        return when {
            path == "/tmdb/3/configuration" -> json("""{"images":{}}""")
            path == "/tmdb/3/search/movie" -> json(
                when (query) {
                    "Sintel" -> """{"results":[{"id":45745,"title":"Sintel","release_date":"2010-09-27"}]}"""
                    "Tears of Steel" -> """{"results":[{"id":133701,"title":"Tears of Steel","release_date":"2012-09-26"}]}"""
                    else -> """{"results":[]}"""
                },
            )
            path == "/tmdb/3/search/tv" -> json(if (query == "Agent 327") """{"results":[{"id":70001,"name":"Agent 327","first_air_date":"2017-05-15"}]}""" else """{"results":[]}""")
            path == "/tmdb/3/movie/45745" -> json(
                """{"id":45745,"title":"Sintel","overview":"A girl and her dragon.","imdb_id":"tt1727587",""" +
                    """"credits":{"cast":[{"id":1001,"name":"Halina Reijn","character":"Sintel","profile_path":"/halina.png"},{"id":1002,"name":"Thom Hoffman","character":"Shaman"}]},""" +
                    """"recommendations":{"results":[{"id":133701,"title":"Tears of Steel","release_date":"2012-09-26"}]}}""",
            )
            path == "/tmdb/3/movie/133701" -> json("""{"id":133701,"title":"Tears of Steel","imdb_id":"tt2285752","credits":{"cast":[]},"recommendations":{"results":[]}}""")
            path == "/tmdb/3/tv/70001" -> json("""{"id":70001,"name":"Agent 327","external_ids":{"imdb_id":"tt7000001"},"credits":{"cast":[]},"recommendations":{"results":[]}}""")
            path == "/tmdb/3/trending/all/day" -> json(
                """{"results":[{"id":45745,"media_type":"movie","title":"Sintel","release_date":"2010-09-27"},""" +
                    """{"id":9,"media_type":"movie","title":"A Film Nobody Has","release_date":"2026-01-01"},{"id":70001,"media_type":"tv","name":"Agent 327","first_air_date":"2017-05-15"}]}""",
            )
            path == "/tmdb/3/person/1001" -> json(
                """{"id":1001,"name":"Halina Reijn","profile_path":"/halina.png","biography":"A Dutch actress.",""" +
                    """"combined_credits":{"cast":[{"id":45745,"media_type":"movie","title":"Sintel","release_date":"2010-09-27"},{"id":5,"media_type":"movie","title":"Not In The Playlist"}]}}""",
            )
            path == "/omdb/" -> json(
                if (u.queryParameter("i") == "tt1727587") """{"Response":"True","imdbRating":"7.4","Ratings":[{"Source":"Rotten Tomatoes","Value":"76%"}]}"""
                else """{"Response":"False","Error":"Incorrect IMDb ID."}""",
            )
            path == "/os/api/v1/subtitles" -> json(
                """{"data":[{"attributes":{"language":"en","release":"Sintel.2010.Open.Movie","download_count":900,"files":[{"file_id":111}]}},""" +
                    """{"attributes":{"language":"de","release":"Sintel German","download_count":50,"files":[{"file_id":222}]}}]}""",
            )
            path == "/os/api/v1/download" ->
                if (request.body.readUtf8().contains("\"file_id\":1}")) MockResponse().setResponseCode(400).setBody("""{"message":"Invalid file_id"}""")
                else json("""{"link":"${url("/os/api/v1/file.srt")}","remaining":4}""")
            path == "/os/api/v1/file.srt" -> MockResponse().setHeader("Content-Type", "application/x-subrip").setBody(
                "1\n00:00:00,500 --> 00:00:04,000\nHello from the internet\n\n2\n00:00:04,500 --> 00:00:08,000\nSecond line\n\n3\n00:00:08,500 --> 00:00:11,000\nThe end\n",
            )
            else -> MockResponse().setResponseCode(404)
        }
    }

    /** How often the scores service was asked (tests check that nothing is sent while scores are off). */
    val espnRequests = java.util.concurrent.atomic.AtomicInteger()

    /** ESPN's scoreboards: Arsenal 1–0 Chelsea in the Premier League since this half-hour, listed on Aurora News; no other games. */
    private fun espn(path: String): MockResponse {
        espnRequests.incrementAndGet()
        // A game's page (0.7.4): line-ups and the table for Arsenal v Chelsea.
        if (path == "/espn/soccer/eng.1/summary") return MockResponse().setBody(
            """{"rosters":[{"team":{"displayName":"Arsenal"},"roster":[{"starter":true,"athlete":{"displayName":"David Raya"}}]},""" +
                """{"team":{"displayName":"Chelsea"},"roster":[{"starter":true,"athlete":{"displayName":"Robert Sanchez"}}]}],""" +
                """"standings":{"groups":[{"standings":{"entries":[{"team":"Arsenal","stats":[{"name":"gamesPlayed","displayValue":"13"},{"name":"points","displayValue":"30"}]}]}}]}}""",
        )
        if (path != "/espn/soccer/eng.1/scoreboard") return MockResponse().setBody("""{"events":[]}""")
        val now = System.currentTimeMillis()
        val kickoff = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(now - now % (30 * 60_000L)))
        fun team(at: String, id: String, name: String) =
            """{"homeAway":"$at","score":"${if (at == "home") 1 else 0}","team":{"id":"$id","displayName":"$name","shortDisplayName":"$name","name":"$name"}}"""
        return MockResponse().setBody(
            """{"events":[{"id":"9001","date":"$kickoff","name":"Chelsea at Arsenal","competitions":[{"status":{"type":{"state":"in","shortDetail":"12'"}},""" +
                """"competitors":[${team("home", "359", "Arsenal")},${team("away", "363", "Chelsea")}],"broadcasts":[{"market":"national","names":["Aurora News"]}]}]}]}""",
        )
    }

    /** A small generated picture (a colour from its name), so posters, backdrops and stills load like real ones. */
    /** README screenshots: posters and backdrops drawn like art (a gradient, soft light, the title), not flat colour. */
    @Volatile var pretty = false

    private fun image(path: String): ByteArray {
        val wide = path.contains("back_") || path.contains("ep_")
        val bitmap = if (pretty) prettyImage(path, wide) else
            android.graphics.Bitmap.createBitmap(if (wide) 64 else 40, if (wide) 36 else 60, android.graphics.Bitmap.Config.ARGB_8888)
                .apply { eraseColor(0xFF000000.toInt() or (path.hashCode() and 0x7F7F7F)) }
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private val posterTitles = mapOf(
        "511" to "Big Buck Bunny", "512" to "Sintel", "513" to "Tears of Steel", "514" to "Elephants Dream",
        "s21" to "Agent 327", "s22" to "Long Show",
    )

    private fun prettyImage(path: String, wide: Boolean): android.graphics.Bitmap {
        val w = if (wide) 960 else 400
        val h = if (wide) 540 else 600
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val hue = ((path.hashCode() and 0x7FFFFFFF) % 360).toFloat()
        val top = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.62f))
        val bottom = android.graphics.Color.HSVToColor(floatArrayOf((hue + 45) % 360, 0.85f, 0.16f))
        canvas.drawPaint(android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, w * 0.4f, h.toFloat(), top, bottom, android.graphics.Shader.TileMode.CLAMP)
        })
        val light = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; alpha = 26 }
        repeat(3) { i -> canvas.drawCircle(w * (0.2f + 0.32f * i), h * (0.28f + 0.14f * (i % 2)), h * (0.2f + 0.07f * i), light) }
        val title = posterTitles[path.substringAfter("poster_").substringBefore(".")]
        if (!wide && title != null) {
            val text = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE; textSize = 50f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                textAlign = android.graphics.Paint.Align.CENTER; setShadowLayer(8f, 0f, 3f, android.graphics.Color.BLACK)
            }
            val words = title.split(' ')
            val lines = if (words.size > 1 && text.measureText(title) > w * 0.86f) words.chunked((words.size + 1) / 2) { it.joinToString(" ") } else listOf(title)
            lines.forEachIndexed { i, line -> canvas.drawText(line, w / 2f, h * 0.76f + i * 58f, text) }
        }
        return bitmap
    }

    /** The method of each request to the test ClearKey licence servers. */
    val keyRequests = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** Each request for a cookie-guarded stream ("guard-x"…), marked "(refused)" when its cookie was missing. */
    val guarded = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** Each file asked of the fake Jio CDN, marked "(no token)" when the request lacked it. */
    val jioRequests = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** The Range header of each request for the made-up-length live channel ("none" when it had none). */
    val liveRanges = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** The archive links asked for (/timeshift/…), in order. */
    val archiveRequests = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** The actions the fake Stalker portal was asked for, in order. */
    val stalkerActions = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** The same as "type/action" ("vod/create_link"). */
    val stalkerCalls = java.util.concurrent.CopyOnWriteArrayList<String>()

    /**
     * A Stalker portal (at /c/, its API at /portal.php) for the MAC 00:1A:79:00:00:01 only: a token, two genres and the
     * five channels; it answers nothing without the token, and create_link gives the test stream with a fresh token.
     */
    private fun stalker(request: RecordedRequest): MockResponse {
        val q = request.requestUrl!!
        val action = q.queryParameter("action").orEmpty()
        val type = q.queryParameter("type").orEmpty()
        stalkerActions += action
        stalkerCalls += "$type/$action"
        fun js(body: String) = MockResponse().setBody("""{"js":$body}""")
        if (request.getHeader("Cookie")?.contains("mac=00:1A:79:00:00:01") != true) return js("[]")
        if (action != "handshake" && request.getHeader("Authorization") != "Bearer FIXTURE-TOKEN") return js(""""Authorization failed."""")
        return when (action) {
            "handshake" -> js("""{"token":"FIXTURE-TOKEN"}""")
            "get_genres" -> js("""[{"id":"*","title":"All"},{"id":"1","title":"News & Sports"},{"id":"2","title":"Entertainment"}]""")
            "get_all_channels" -> js(
                channelNames.mapIndexed { i, name ->
                    // Aurora News keeps a 3-day archive (72 hours), played through the portal's guide (GitHub #111).
                    val archive = if (i == 0) ""","tv_archive":"1","tv_archive_duration":"72"""" else ""
                    """{"id":"${100 + i}","name":"$name","number":"${i + 1}","cmd":"ffmpeg http://localhost/ch/hls_$i.m3u8","tv_genre_id":"${if (i < 2) 1 else 2}","xmltv_id":"ch$i"$archive}"""
                }.joinToString(",", """{"total_items":5,"data":[""", "]}"),
            )
            "create_link" -> when (type) {
                // Films, episodes and the archive play the same test stream, with a fresh token too.
                "vod", "tv_archive" -> js("""{"cmd":"ffmpeg ${url("/mag/hls/master.m3u8")}?$type=1&play_token=fresh"}""")
                else -> {
                    val i = Regex("hls_([0-9]+)").find(q.queryParameter("cmd").orEmpty())?.groupValues?.get(1) ?: "0"
                    js("""{"cmd":"ffmpeg ${url("/mag/hls/master.m3u8")}?ch=$i&play_token=fresh"}""")
                }
            }
            // GitHub #108: two films in one group, and a series of three episodes in one season.
            "get_categories" -> js(if (type == "series") """[{"id":"9","title":"Portal Drama"}]""" else """[{"id":"*","title":"All"},{"id":"3","title":"Portal Action"}]""")
            "get_ordered_list" -> when {
                q.queryParameter("movie_id") != null -> js("""{"total_items":1,"data":[{"id":"7:1","name":"Season 1","cmd":"season-7-1","series":[1,2,3]}]}""")
                type == "series" -> js("""{"total_items":1,"max_page_items":14,"data":[{"id":"7","name":"Portal Series","category_id":"9","description":"A portal's series."}]}""")
                else -> js("""{"total_items":2,"max_page_items":14,"data":[{"id":"501","name":"Portal Film","cmd":"/media/file_501.mpg","category_id":"3"},{"id":"502","name":"Second Portal Film","cmd":"/media/file_502.mpg","category_id":"3"}]}""")
            }
            // The portal's own guide: the hours of the asked day, each its own programme id.
            "get_simple_data_table" -> {
                val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).parse(q.queryParameter("date").orEmpty())?.time?.div(1000) ?: 0L
                js((0 until 24).joinToString(",", """{"total_items":24,"max_page_items":24,"data":[""", "]}") { h ->
                    """{"id":"p$h","name":"Portal archive $h","descr":"From the archive.","start_timestamp":"${day + h * 3600}","stop_timestamp":"${day + (h + 1) * 3600}","mark_archive":"1"}"""
                })
            }
            // GitHub #142: the portal's own guide for every channel, three hours from the last full hour.
            "get_epg_info" -> {
                val hour = System.currentTimeMillis() / 1000 / 3600 * 3600
                js(channelNames.indices.joinToString(",", """{"data":{""", "}}") { i ->
                    "\"${100 + i}\":" + (0 until 3).joinToString(",", "[", "]") { h ->
                        """{"id":"e$i$h","name":"Portal ${channelNames[i]} ${h + 1}","descr":"From the portal.","start_timestamp":"${hour + h * 3600}","stop_timestamp":"${hour + (h + 1) * 3600}"}"""
                    }
                })
            }
            // GitHub #109: this portal's login is user / pass.
            "do_auth" -> js(if (q.queryParameter("login") == "user" && q.queryParameter("password") == "pass") "true" else "false")
            else -> js("{}")
        }
    }

    fun shutdown() = server.shutdown()

    val channelNames = listOf("Aurora News", "Beacon Sports", "Cobalt Movies", "Delta Kids", "Ember Music")

    /** EDEM's archive list runs from the programme's start ([utc], seconds) up to now: one 4 s segment each. */
    private fun edemSegments(utc: String?): Int =
        ((System.currentTimeMillis() / 1000 - (utc?.toLongOrNull() ?: 0)) / 4 + 1).coerceIn(60, 3_000).toInt()

    /** A live list of the last three 4 s segments, moving with the clock (each segment its own clock, so marked). */
    /** Ten-minute programmes from 45 minutes ago, the one on air 5 minutes old: "W1 show 1"… "W1 show 5" is on now. */
    private fun windowGuide() = buildString {
        val time = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.ROOT)
        val from = System.currentTimeMillis() - 45 * 60_000L
        append("<tv>")
        for (c in 1..2) append("<channel id=\"w$c\"><display-name>Window $c</display-name></channel>")
        for (c in 1..2) for (i in 0..11) append("<programme channel=\"w$c\" start=\"${time.format(from + i * 600_000L)}\" stop=\"${time.format(from + (i + 1) * 600_000L)}\"><title>W$c show ${i + 1}</title></programme>")
        append("</tv>")
    }

    private fun liveWindow(dir: String = "", parts: Int = 3): String {
        val first = System.currentTimeMillis() / 4_000 - parts + 3
        return "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:$first\n#EXT-X-DISCONTINUITY-SEQUENCE:$first\n" +
            (0 until parts).joinToString("") { i -> "#EXT-X-DISCONTINUITY\n#EXTINF:4.000000,\n${dir}seg0${(first + i) % 3}.ts\n" }
    }

    private fun playlist(copy: String = "") = buildString {
        appendLine("""#EXTM3U url-tvg="${url("/epg.xml")}"""")
        channelNames.forEachIndexed { i, name ->
            val group = if (i < 2) "News & Sports" else "Entertainment"
            // Aurora News keeps a 3-day archive (catch-up), served by the same test stream.
            val archive = if (i == 0) """ catchup="default" catchup-source="${url("/hls/master.m3u8")}?archive={utc}-{duration}" catchup-days="3"""" else ""
            appendLine("""#EXTINF:-1 tvg-id="ch$i" tvg-chno="${i + 1}" group-title="$group"$archive,$name""")
            appendLine(url("/hls/master.m3u8") + "?ch=$i$copy")
        }
    }

    /** [BIG_COUNT] channels in one list ("Big 1"…), all on the bundled HLS stream. */
    /** The right keys, then a wrong key ID; the links have no ".mpd", so the playlist says it's DASH. */
    private fun drmPlaylist() = buildString {
        appendLine("#EXTM3U")
        appendLine("#KODIPROP:inputstream.adaptive.license_type=clearkey")
        appendLine("#KODIPROP:inputstream.adaptive.license_key=$DRM_KID:$DRM_KEY")
        appendLine("#KODIPROP:inputstream.adaptive.manifest_type=mpd")
        appendLine("""#EXTINF:-1 tvg-chno="1",Locked Box""")
        appendLine(url("/drm/manifest"))
        appendLine("""#EXTINF:-1 tvg-chno="2",Wrong Key""")
        appendLine("#KODIPROP:inputstream.adaptive.license_type=org.w3.clearkey")
        appendLine("#KODIPROP:inputstream.adaptive.license_key=00112233445566778899aabbccddeeff:$DRM_KEY")
        appendLine("#KODIPROP:inputstream.adaptive.manifest_type=mpd")
        appendLine(url("/drm/manifest") + "?wrong=1")
    }

    /** [guide]: with tvg-ids and a guide of [BIG_GUIDE_PROGRAMMES] programmes a channel, the size of the Fire TV reports' (100,000). */
    private fun bigPlaylist(guide: Boolean = false, ts: Boolean = false) = buildString {
        appendLine(if (guide) """#EXTM3U url-tvg="${url("/bigguide.xml")}"""" else "#EXTM3U")
        for (i in 1..BIG_COUNT) {
            appendLine(if (guide) """#EXTINF:-1 tvg-id="b$i" tvg-chno="$i",Big $i""" else """#EXTINF:-1 tvg-chno="$i",Big $i""")
            appendLine(if (ts) url("/live/plain/$i.ts") else url("/hls/master.m3u8") + "?big=$i")
        }
    }

    private fun xtreamStreams() = channelNames.mapIndexed { i, name ->
        val groups = if (extraLiveGroup && i == 2) ""","category_ids":[2,3]""" else ""
        """{"num":${i + 1},"name":"$name","stream_id":${i + 1},"stream_icon":"","epg_channel_id":"ch$i","category_id":"${if (i < 2) 1 else 2}"$groups,"tv_archive":0}"""
    }.joinToString(",", "[", "]")

    private fun guide(channels: List<Pair<String, String>> = channelNames.mapIndexed { i, name -> "ch$i" to name }, programmes: Int = 16): String {
        val now = System.currentTimeMillis()
        val slot = 30 * 60_000L
        val start = now - now % slot - 2 * slot
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?><tv>""")
            channels.forEach { (id, name) -> appendLine("""<channel id="$id"><display-name>$name</display-name></channel>""") }
            channels.forEach { (id, name) ->
                // Beacon Sports' shows are sport (Sports on now lists them); the titles stay the same for the other tests.
                val category = if (name == "Beacon Sports") "<category>Sports</category>" else ""
                for (k in 0 until programmes) {
                    val s = start + k * slot
                    // Discussion #199: one of Beacon Sports' later shows is basketball too, so Sports has two sports to pick.
                    val kind = if (name == "Beacon Sports" && k == 6) "<category>Basketball</category>" else ""
                    // The scores tests' live game: on Beacon Sports now and for at least the next hour.
                    val sub = if (name == "Beacon Sports" && k in 1..4) "<sub-title>Arsenal v Chelsea</sub-title>" else ""
                    // Aurora News' show on now is a first showing (the guide's "New").
                    val isNew = if (name == "Aurora News" && k == 2) "<new/>" else ""
                    // GitHub #102: Aurora News' programmes have a picture.
                    val icon = if (name == "Aurora News") """<icon src="${url("/img/prog_$k.png")}"/>""" else ""
                    appendLine("""<programme start="${fmt(s)}" stop="${fmt(s + slot)}" channel="$id"><title>$name Show ${k + 1}</title>$sub$category$kind<desc>Episode ${k + 1} of $name.</desc>$isNew$icon</programme>""")
                }
            }
            appendLine("</tv>")
        }
    }

    /**
     * A made-up AI service in OpenAI's chat format, for the assistant's tests: "subtitles" changes the subtitle size,
     * "radar" explains the Radar setting, anything else gets a plain answer; after a tool it says what happened.
     */
    private fun ai(request: RecordedRequest, path: String): MockResponse {
        if (path.endsWith("/models")) return MockResponse().setBody("""{"data":[{"id":"fixture-small"},{"id":"fixture-large"}]}""")
        val body = org.json.JSONObject(request.body.readUtf8())
        aiRequests += body
        val messages = body.getJSONArray("messages")
        val last = messages.getJSONObject(messages.length() - 1)
        fun reply(message: org.json.JSONObject, finish: String) = MockResponse().setBody(
            org.json.JSONObject().put("choices", org.json.JSONArray().put(org.json.JSONObject().put("finish_reason", finish).put("message", message.put("role", "assistant")))).toString(),
        )
        fun answer(text: String) = reply(org.json.JSONObject().put("content", text), "stop")
        fun call(name: String, args: org.json.JSONObject) = reply(
            org.json.JSONObject().put("content", org.json.JSONObject.NULL).put(
                "tool_calls",
                org.json.JSONArray().put(org.json.JSONObject().put("id", "call_${messages.length()}").put("type", "function").put("function", org.json.JSONObject().put("name", name).put("arguments", args.toString()))),
            ),
            "tool_calls",
        )
        if (last.getString("role") == "tool") {
            val result = last.getString("content")
            return answer(
                when {
                    result.startsWith("Changed") -> "Subtitles are Large now."
                    result.contains("recent_log") -> "The server stopped sending the picture. If it keeps happening, send a report."
                    else -> "Radar is in Settings, under TV guide."
                },
            )
        }
        val q = last.getString("content").lowercase()
        // AI subtitles: a translation is the line, marked.
        if (messages.getJSONObject(0).optString("content").startsWith("You translate TV subtitles")) return answer("[translated] " + last.getString("content")).setBodyDelay(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
        return when {
            "subtitle" in q -> call("change_setting", org.json.JSONObject().put("id", "setting_subtitle_size").put("value", "LARGE"))
            "radar" in q -> call("setting_details", org.json.JSONObject().put("id", "setting_show_radar"))
            "stopping" in q -> call("playback_check", org.json.JSONObject())
            else -> answer("Hello from the test AI.")
        }
    }

    /** The MPEG-TS [ts] with its pictures' times (25 a second) rounded down to every second one's: two pictures each time. */
    private fun inPairs(ts: ByteArray): ByteArray {
        for (packet in 0 until ts.size - 187 step 188) {
            val starts = ts[packet + 1].toInt() and 0x40 != 0
            val payload = packet + 4 + if (ts[packet + 3].toInt() and 0x20 != 0) 1 + (ts[packet + 4].toInt() and 0xFF) else 0
            fun at(i: Int) = ts[payload + i].toLong() and 0xFF
            // A video packet's header (00 00 01 E0) that says a time.
            if (!starts || payload + 14 > packet + 188 || at(0) + at(1) != 0L || at(2) != 1L || at(3) != 0xE0L || at(7) and 0x80 == 0L) continue
            var time = (at(9) shr 1 and 7 shl 30) or (at(10) shl 22) or (at(11) shr 1 shl 15) or (at(12) shl 7) or (at(13) shr 1)
            time -= time % (2 * 90_000 / 25)
            ts[payload + 9] = ((at(9) and 0xF1) or (time shr 30 and 7 shl 1)).toByte()
            ts[payload + 10] = (time shr 22).toByte()
            ts[payload + 11] = ((time shr 15 shl 1) or 1).toByte()
            ts[payload + 12] = (time shr 7).toByte()
            ts[payload + 13] = ((time shl 1) or 1).toByte()
        }
        return ts
    }

    private fun asset(path: String): MockResponse = try {
        val bytes = assets.open(path).use { it.readBytes() }
        val type = when {
            path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
            path.endsWith(".ts") -> "video/mp2t"
            path.endsWith(".mpd") -> "application/dash+xml"
            path.endsWith(".mp4") || path.endsWith(".m4s") -> "video/mp4"
            path.endsWith(".vtt") -> "text/vtt"
            else -> "application/octet-stream"
        }
        MockResponse().setHeader("Content-Type", type).setBody(Buffer().write(bytes))
    } catch (e: java.io.IOException) {
        MockResponse().setResponseCode(404)
    }

    companion object {
        const val BIG_COUNT = 400
        const val BIG_GUIDE_PROGRAMMES = 250
        /** Films and series in the fixture's Movies & Series (5 + 3). */
        const val LIBRARY_COUNT = 8
        /** When "Agent 327" last got episodes (seconds, as Xtream sends it). */
        const val SERIES_UPDATED = 1_735_689_600L
        /** The test stream's ClearKey key ID and key. */
        const val DRM_KID = "a7e61c373e219033c21091fa607bf3b8"
        const val DRM_KEY = "76a6c65c5ea762046bd749a2e632ccbb"
    }
}

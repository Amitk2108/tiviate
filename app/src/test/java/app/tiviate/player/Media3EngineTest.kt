package app.tiviate.player

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.BufferPreset
import app.tiviate.data.sync.HttpClients
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.LooperMode

@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class Media3EngineTest {

    /** TOX3 reports ("no sound on some HD channels"): a report now says which tracks a channel has and which one plays. */
    @Test
    fun theTracksNoteSaysWhatIsChosenAndWhatTheDeviceCantPlay() {
        fun group(f: androidx.media3.common.Format, supported: Boolean, selected: Boolean) = androidx.media3.common.Tracks.Group(
            androidx.media3.common.TrackGroup(f), false,
            intArrayOf(if (supported) androidx.media3.common.C.FORMAT_HANDLED else androidx.media3.common.C.FORMAT_UNSUPPORTED_SUBTYPE), booleanArrayOf(selected),
        )
        fun format(mime: String) = androidx.media3.common.Format.Builder().setSampleMimeType(mime)
        val video = group(format(androidx.media3.common.MimeTypes.VIDEO_H265).setWidth(1920).setHeight(1080).build(), supported = true, selected = true)
        val lithuanian = group(format(androidx.media3.common.MimeTypes.AUDIO_AAC).setChannelCount(2).setLanguage("lt").build(), supported = true, selected = true)
        val english = group(format(androidx.media3.common.MimeTypes.AUDIO_AC3).setChannelCount(6).setLanguage("en").build(), supported = false, selected = false)
        assertEquals(
            "video HEVC 1920×1080 *; audio AAC Stereo lt *, Dolby Digital 5.1 en (can't play)",
            describeTracks(androidx.media3.common.Tracks(listOf(video, lithuanian, english))),
        )
        assertEquals("a silent channel says so", "video HEVC 1920×1080 *; audio none", describeTracks(androidx.media3.common.Tracks(listOf(video))))
        // Reports 255–295: past the decoder's declared limits, played anyway; not "can't play".
        val beyond = androidx.media3.common.Tracks.Group(
            androidx.media3.common.TrackGroup(format(androidx.media3.common.MimeTypes.VIDEO_H265).setWidth(1920).setHeight(1080).build()), false,
            intArrayOf(androidx.media3.common.C.FORMAT_EXCEEDS_CAPABILITIES), booleanArrayOf(true),
        )
        assertEquals("video HEVC 1920×1080 * (beyond specs); audio none", describeTracks(androidx.media3.common.Tracks(listOf(beyond))))
    }

    /** Fire TV reports 280, 291 (384 MB heap, out of memory while a film played): the buffer stays within a quarter of it. */
    @Test
    fun theBufferFitsTheHeap() {
        val mb = 1L shl 20
        assertEquals(96 * mb, bufferLimitBytes(384 * mb).toLong())
        assertEquals("a big heap keeps Media3's own size", 144 * mb, bufferLimitBytes(1024 * mb).toLong())
        assertEquals("a tiny heap still buffers", 16 * mb, bufferLimitBytes(32 * mb).toLong())
    }

    /** 11 reports: a panel's 407 reached Tiviate as an error with no response and read as "Can't reach the stream". */
    @Test
    fun a407WithoutAResponseMeansTheAccountIsBusy() {
        val error = java.io.IOException(java.net.ProtocolException("Received HTTP_PROXY_AUTH (407) code while not using proxy"))
        assertEquals(407, httpStatus(error))
        assertEquals(
            PlaybackIssue.ACCOUNT_BUSY,
            PlaybackIssue.classify(httpStatus(error), androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
        )
        assertEquals(null, httpStatus(java.io.IOException("Connection reset")))
    }

    @Test
    fun englishChannelsGetSubtitlesHindiChannelsDoNot() {
        assertTrue(autoSubtitles(audioLanguage = "en", enabled = true, forAll = false))
        assertTrue(autoSubtitles(audioLanguage = "eng", enabled = true, forAll = false))
        assertFalse(autoSubtitles(audioLanguage = "hi", enabled = true, forAll = false))
        assertFalse("unknown language: leave them off", autoSubtitles(audioLanguage = null, enabled = true, forAll = false))
        assertFalse("setting off", autoSubtitles(audioLanguage = "en", enabled = false, forAll = false))
        assertFalse("subtitles for all channels already decide", autoSubtitles(audioLanguage = "en", enabled = true, forAll = true))
        assertEquals(1, pickSubtitle(listOf("hi", "en", null)))
        assertEquals(2, pickSubtitle(listOf("hi", "ta", null)))
        assertEquals(null, pickSubtitle(listOf("hi", "ta")))
    }

    @Test
    fun audioSyncShiftsTheClockButNeverBelowZero() {
        assertEquals(1_250_000L, shiftAudioClock(1_000_000L, 250_000L))
        assertEquals(750_000L, shiftAudioClock(1_000_000L, -250_000L))
        assertEquals(0L, shiftAudioClock(100_000L, -500_000L))
        val unknown = androidx.media3.exoplayer.audio.AudioSink.CURRENT_POSITION_NOT_SET
        assertEquals(unknown, shiftAudioClock(unknown, 250_000L))
    }

    /** Crash report #132 (0.8.3): an rtsp:// channel crashed Tiviate; a link of a kind it can't play shows the error card. */
    @Test
    fun aLinkOfAKindTiviateCantPlayShowsTheErrorInsteadOfCrashing() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        engine.play("https://cdn.example/live.ism/Manifest", emptyMap(), "Tiviate", "ss") // Smooth Streaming: no player part
        assertEquals(PlaybackIssue.UNSUPPORTED_FORMAT, engine.state.value.issue)
        assertFalse(engine.state.value.isBuffering)
        engine.release()
    }

    /** Report #132: rtsp:// channels (cameras, some providers) play. */
    @Test
    fun anRtspLinkGetsAPlayer() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        engine.play("rtsp://camera.example/live", emptyMap(), "Tiviate", "cam")
        assertNull(engine.state.value.issue)
        assertTrue("it is starting", engine.state.value.isBuffering)
        engine.release()
    }

    /** Reddit (Google TV Streamer, Android 14 QMS): the video asks the TV for its frame rate only with "Match refresh rate" on. */
    @Test
    fun theFrameRateIsOnlyAskedForWithMatchRefreshRateOn() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        assertEquals(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, engine.player.videoChangeFrameRateStrategy)
        engine.reconfigure(AppSettings(matchRefreshRate = true))
        assertEquals(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS, engine.player.videoChangeFrameRateStrategy)
        engine.reconfigure(AppSettings(matchRefreshRate = false))
        assertEquals(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, engine.player.videoChangeFrameRateStrategy)
        engine.release()
    }

    @Test
    fun constructsWithIdleStateAndRebuildsOnSettingsChange() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        assertFalse(engine.state.value.isPlaying)
        assertEquals(null, engine.state.value.channelKey)
        val before = engine.player
        engine.reconfigure(AppSettings(bufferPreset = BufferPreset.LARGE))
        assertFalse("buffer preset change must rebuild the player", before === engine.player)
        engine.release()
    }

    @Test
    fun audioLanguageForAllChannelsIsPreferred() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        assertEquals(emptyList<String>(), engine.player.trackSelectionParameters.preferredAudioLanguages)
        val before = engine.player
        engine.reconfigure(AppSettings(preferredAudioLanguage = "hi"))
        assertEquals(listOf("hi"), engine.player.trackSelectionParameters.preferredAudioLanguages)
        assertTrue("a language change must not rebuild the player", before === engine.player)
        engine.reconfigure(AppSettings(preferredAudioLanguage = null))
        assertEquals(emptyList<String>(), engine.player.trackSelectionParameters.preferredAudioLanguages)
        engine.release()
    }

    @Test
    fun subtitlesForAllChannelsTurnTextOnWithTheLanguage() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings(subtitlesForAll = true, preferredTextLanguage = "en"))
        val p = engine.player.trackSelectionParameters
        assertFalse(androidx.media3.common.C.TRACK_TYPE_TEXT in p.disabledTrackTypes)
        assertEquals(listOf("en"), p.preferredTextLanguages)
        engine.reconfigure(AppSettings(subtitlesForAll = false))
        assertTrue(androidx.media3.common.C.TRACK_TYPE_TEXT in engine.player.trackSelectionParameters.disabledTrackTypes)
        engine.release()
    }

    /**
     * A channel's own subtitle pick stays on when an unrelated preference changes (audio language, quality):
     * only a change of the "for all channels" choice itself may overrule it.
     */
    @Test
    fun aChannelSubtitlePickSurvivesAnUnrelatedPreferenceChange() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        engine.play("rtsp://camera.example/live", emptyMap(), "Tiviate", "cam")
        // What a successful pick leaves behind: text on for this channel.
        engine.player.trackSelectionParameters = engine.player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false).build()
        engine.selectText(TrackOption(0, 0, "English", selected = true, language = "en"))
        engine.reconfigure(AppSettings(preferredAudioLanguage = "hi"))
        assertFalse("the pick stays on", androidx.media3.common.C.TRACK_TYPE_TEXT in engine.player.trackSelectionParameters.disabledTrackTypes)
        engine.reconfigure(AppSettings(preferredAudioLanguage = "hi", subtitlesForAll = true))
        engine.reconfigure(AppSettings(preferredAudioLanguage = "hi", subtitlesForAll = false))
        assertTrue("the \"for all channels\" choice still decides", androidx.media3.common.C.TRACK_TYPE_TEXT in engine.player.trackSelectionParameters.disabledTrackTypes)
        engine.release()
    }

    /** Two DVB tracks of the same language (normal + hearing-impaired) must not share a key: a pick couldn't tell them apart. */
    @Test
    fun sameLanguageTracksAreToldApart() {
        fun dvb(id: String, roleFlags: Int = 0) = androidx.media3.common.Format.Builder()
            .setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_DVBSUBS).setLanguage("en").setId(id).setRoleFlags(roleFlags).build()
        assertNotEquals(trackKey(dvb("101")), trackKey(dvb("102")))
        assertNotEquals(trackKey(dvb("101")), trackKey(dvb("101", androidx.media3.common.C.ROLE_FLAG_CAPTION)))
        assertEquals(trackKey(dvb("101")), trackKey(dvb("101")))
    }

    @Test
    fun aGiveUpTheCallerTakesOverKeepsTheSpinnerWithoutTheErrorCard() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        var asked: PlaybackIssue? = null
        engine.onGiveUp = { i, _ -> asked = i; true }
        engine.play("http://127.0.0.1:9/x", emptyMap(), "ua", "k")
        engine.gaveUp(PlaybackIssue.CHANNEL_UNAVAILABLE, "HTTP 404")
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, asked)
        // ExoPlayer reports the idle state after the error that led here; the spinner must outlast it.
        engine.player.prepare()
        engine.player.stop()
        engine.state.value.let {
            assertNull("no error card while the caller looks for another link", it.issue)
            assertTrue("the spinner stays", it.isBuffering)
            assertEquals("k", it.channelKey)
        }

        engine.showIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, "HTTP 404")
        engine.state.value.let {
            assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, it.issue)
            assertEquals("HTTP 404", it.issueDetail)
            assertFalse(it.isBuffering)
        }

        engine.onGiveUp = { _, _ -> false }
        engine.play("http://127.0.0.1:9/x", emptyMap(), "ua", "k")
        engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, engine.state.value.issue)
        engine.release()
    }

    /**
     * GitHub #31 (Markíza): a server that ignores the archive's query answers with its live window, so the "archive" was
     * live TV. Only the live link plus a query is judged: dedicated archive paths (timeshift_abs, /timeshift/) can look live.
     */
    @Test
    fun anArchiveQueryTheServerIgnoredIsSeenAsLive() {
        val live = "http://h/ch/playlist.m3u8?token=x"
        val start = 0L
        val end = 30 * 60_000L // a 30-minute programme
        val now = 2 * 60 * 60_000L // that started two hours ago
        fun ignored(form: String, isLive: Boolean, windowMs: Long, from: Long = start, to: Long = end, windowStart: Long = androidx.media3.common.C.TIME_UNSET) =
            archiveIgnored(form, live, isLive, windowMs, windowStart, from, to, now)
        assertTrue("live window of a minute", ignored("$live&utc=0&lutc=7200", isLive = true, windowMs = 60_000))
        assertTrue("the live window, sealed as a recording (playseek)", ignored("$live&playseek=0-1800", isLive = false, windowMs = 12_000))
        assertFalse("a growing list from the start (EDEM)", ignored("$live&utc=0&lutc=7200", isLive = true, windowMs = 7_000_000))
        assertFalse("a recording of the programme", ignored("$live&utc=0&lutc=7200", isLive = false, windowMs = 1_780_000))
        // Only a playseek list is sealed by Tiviate; any other short recording is a short archive, not live TV (GuideTest).
        assertFalse("a short recording, not sealed", ignored("$live&archive=0-1800", isLive = false, windowMs = 12_000))
        assertFalse("its own archive path", ignored("http://h/ch/timeshift_abs-0.m3u8", isLive = true, windowMs = 60_000))
        assertFalse("just started: can't tell yet", ignored("$live&utc=0", isLive = true, windowMs = 60_000, from = now - 5 * 60_000, to = now + 25 * 60_000))
        assertFalse("the live link itself", ignored(live, isLive = true, windowMs = 60_000))
        // D#99, reports 299 315 244: with a clock in the list, where it starts decides, not how long it is.
        assertFalse("a timeshift from the programme (Flussonic ?utc=)", ignored("$live&utc=0&lutc=7200", isLive = true, windowMs = 60_000, windowStart = start + 60_000))
        assertTrue("the live window, with a clock", ignored("$live&utc=0&lutc=7200", isLive = true, windowMs = 60_000, windowStart = now - 60_000))
        assertFalse("a growing list from the start (EDEM), with a clock", ignored("$live&utc=0", isLive = true, windowMs = 7_000_000, windowStart = start))
    }

    /** D#99: without a clock, the archive's segments against the live list's tell a timeshift from live TV. */
    @Test
    fun theLiveListsSegmentsAreReadForTheComparison() {
        assertEquals(setOf("a.ts", "b.ts"), segmentNames(listOf("http://h/x/a.ts?token=1", "b.ts", "")))
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = when (request.path) {
                "/ch/index.m3u8" -> okhttp3.mockwebserver.MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nvariant/low.m3u8?t=1\n")
                "/ch/variant/low.m3u8?t=1" -> okhttp3.mockwebserver.MockResponse().setBody("#EXTM3U\n#EXTINF:6,\nseg-100.ts?t=9\n#EXTINF:6,\nseg-101.ts\n")
                else -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            assertEquals(setOf("seg-100.ts", "seg-101.ts"), liveSegmentNames(okhttp3.OkHttpClient(), server.url("/ch/index.m3u8").toString(), emptyMap()))
        } finally {
            server.shutdown()
        }
    }

    /** A live channel on a local server, taken into the rewind buffer; returns once the player has been handed the local list. */
    private fun rewinding(server: okhttp3.mockwebserver.MockWebServer): Media3Engine {
        val video = (0..2).map { java.io.File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                if (request.path!!.startsWith("/live/")) okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(video)).setHeader("Content-Type", "video/mp2t")
                else okhttp3.mockwebserver.MockResponse().setResponseCode(404)
        }
        server.start()
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), okhttp3.OkHttpClient(), AppSettings(liveRewind = true))
        engine.play(server.url("/live/1.ts").toString(), emptyMap(), "ua", "live1")
        val until = System.currentTimeMillis() + 15_000
        while (engine.player.currentMediaItem?.localConfiguration?.uri?.scheme != "file") {
            assertTrue("waited for the rewind buffer to start", System.currentTimeMillis() < until)
            Thread.sleep(50)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertTrue(engine.rewindBufferAlive)
        return engine
    }

    /**
     * Rewind live TV keeps its own connection to the channel. Leaving the channel for a past programme (an archive is not
     * buffered) left that connection downloading the live channel next to the archive: two connections on an account that
     * may allow one, for as long as the archive played.
     */
    @Test
    fun leavingALiveChannelForAnArchiveStopsItsRewindBuffer() {
        val server = okhttp3.mockwebserver.MockWebServer()
        val engine = rewinding(server)
        engine.archiveSpan = 0L to 60 * 60_000L
        engine.play(server.url("/archive/1.ts").toString(), emptyMap(), "ua", "live1@0")
        assertFalse("the live channel is no longer taken in", engine.rewindBufferAlive)
        engine.release()
        server.shutdown()
    }

    /** The error card: the player lets go of the stream ("a stalled stream still holds the account's connection"), and so must the buffer. */
    @Test
    fun givingUpOnAChannelStopsItsRewindBuffer() {
        val server = okhttp3.mockwebserver.MockWebServer()
        val engine = rewinding(server)
        engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, engine.state.value.issue)
        assertFalse("nothing is downloaded behind the error card", engine.rewindBufferAlive)
        // "Try again" takes the channel in afresh.
        engine.retryNow()
        // The buffer starts in the background, as it did the first time: waited for the same way.
        val until = System.currentTimeMillis() + 15_000
        while (!engine.rewindBufferAlive && System.currentTimeMillis() < until) {
            Thread.sleep(50)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertTrue(engine.rewindBufferAlive)
        engine.release()
        server.shutdown()
    }

    /** Report 319: a Pluto TV link from a public list gets a session of its own; other links stay as they are. */
    @Test
    fun aPlutoLinkGetsItsOwnSession() {
        val shared = "https://service-stitcher.clusters.pluto.tv/v1/stitch/embed/hls/channel/abc/master.m3u8?appName=web&deviceId=1111&sid=2222&serverSideAds=false"
        assertEquals(
            "https://service-stitcher.clusters.pluto.tv/v1/stitch/embed/hls/channel/abc/master.m3u8?appName=web&deviceId=dev&sid=mine&serverSideAds=false",
            withOwnPlutoSession(shared, "mine", "dev"),
        )
        val other = "https://example.com/live/master.m3u8?sid=2222&deviceId=1111"
        assertEquals(other, withOwnPlutoSession(other, "mine", "dev"))
        assertEquals("https://notpluto.tv/x?sid=1", withOwnPlutoSession("https://notpluto.tv/x?sid=1", "mine", "dev"))
    }

    /** GitHub #105: an archive that can't seek reopens from the new place with the same form of link that played. */
    @Test
    fun aReopenedArchiveKeepsTheFormThatPlayed() {
        val links = listOf("a.ts", "a.m3u8", "timeshift.php")
        assertEquals("a.ts", sameArchiveForm(links, remaining = 2))
        assertEquals("a.m3u8", sameArchiveForm(links, remaining = 1))
        assertEquals("timeshift.php", sameArchiveForm(links, remaining = 0))
        assertNull(sameArchiveForm(links, remaining = 3))
    }

    /** GitHub #105: where a reopened archive starts. Xtream's links name whole minutes, and a jump forward must still go forward. */
    @Test
    fun aReopenedArchiveStartsInsideTheProgrammeOnTheRightStep() {
        val s = 1_800_000_000_000L // on a whole minute
        val e = s + 30 * 60_000
        assertEquals("links with seconds: exactly there", s + 754_000, archiveReopenStart(s, e, 754_000, minutes = false, forwardFromMs = null))
        assertEquals("Xtream: the whole minute", s + 720_000, archiveReopenStart(s, e, 754_000, minutes = true, forwardFromMs = null))
        assertEquals("+10 s from 12:30 doesn't land back at 12:00", s + 780_000, archiveReopenStart(s, e, 760_000, minutes = true, forwardFromMs = 750_000))
        assertEquals("a jump back stays back", s + 660_000, archiveReopenStart(s, e, 700_000, minutes = true, forwardFromMs = null))
        assertEquals("never past the last minute", e - 60_000, archiveReopenStart(s, e, 40 * 60_000, minutes = true, forwardFromMs = 29 * 60_000))
        assertEquals("never before the start", s, archiveReopenStart(s, e, -5_000, minutes = false, forwardFromMs = null))
    }

    /** Discussion #184: the programme on air from its start. Jumps stop a minute short of "now"; an ended link goes on or goes live. */
    @Test
    fun theProgrammeOnAirPlaysUpToNowThenLive() {
        val s = 1_800_000_000_000L
        val e = s + 60 * 60_000 // on air until s + 60 min
        val now = s + 20 * 60_000
        assertEquals("a jump stops a minute short of now", 19 * 60_000L, onAirSeekLimit(s, now))
        assertEquals("never below the start", 0L, onAirSeekLimit(s, s + 30_000))
        assertTrue("20 min opened at 20 min: the next 20 min follow", archiveGoesOn(s, e, 0, 20 * 60_000, s + 40 * 60_000))
        assertFalse("caught up with now: live", archiveGoesOn(s, e, 18 * 60_000, 19 * 60_000, s + 20 * 60_000))
        assertFalse("the programme's end: live", archiveGoesOn(s, e, 40 * 60_000, 59 * 60_000, s + 80 * 60_000))
        assertFalse("a link that stopped in its first minute isn't opened again and again", archiveGoesOn(s, e, 0, 10_000, s + 20 * 60_000))

        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        val start = System.currentTimeMillis() - 20 * 60_000
        engine.archiveSpan = start to start + 60 * 60_000
        engine.archiveToNow = true
        engine.seekTo(50 * 60_000L)
        assertTrue("not past now (${engine.seekInfo()?.positionMs})", engine.seekInfo()!!.positionMs in 18 * 60_000L..19 * 60_000L + 1_000) // "now" moves on between the two clock reads
        engine.archiveToNow = false // a programme that ended: the whole of it, as before
        engine.seekTo(50 * 60_000L)
        assertEquals(50 * 60_000L, engine.seekInfo()!!.positionMs)
        engine.release()
    }
}

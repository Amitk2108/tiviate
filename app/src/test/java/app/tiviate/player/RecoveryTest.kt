package app.tiviate.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {

    @Test
    fun backoffThenGivesUp() {
        val p = RetryPolicy()
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), (0..4).map { p.nextDelay(it) })
        assertNull(p.nextDelay(5))
    }
}

class PlaybackIssueTest {

    /** GitHub #217 (PL| Paramount Channel HD): a channel that played, then got bytes it can't read mid-stream, reconnects. */
    @Test
    fun unreadableDataAfterThePictureReconnects() {
        val unsupported = PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        assertEquals(PlaybackIssue.UNKNOWN, PlaybackIssue.classify(null, unsupported, played = true))
        assertEquals(PlaybackIssue.UNKNOWN, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, played = true))
        // Reports 589, 625: damaged Dolby sound mid-stream, "Sample MIME type is null".
        assertEquals(PlaybackIssue.UNKNOWN, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, played = true))
        assertTrue(PlaybackIssue.UNKNOWN.retry.nextDelay(0) != null)
        // Never started: still a format this device can't read. A decoder that can't take it is the device's either way.
        assertEquals(PlaybackIssue.UNSUPPORTED_FORMAT, PlaybackIssue.classify(null, unsupported, played = false))
        assertEquals(PlaybackIssue.UNSUPPORTED_FORMAT, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, played = true))
    }

    @Test
    fun classifiesHttpStatuses() {
        assertEquals(PlaybackIssue.ACCOUNT_BUSY, PlaybackIssue.classify(httpStatus = 458, errorCode = 0))
        assertEquals(PlaybackIssue.ACCOUNT_BUSY, PlaybackIssue.classify(httpStatus = 407, errorCode = 0))
        assertEquals(PlaybackIssue.ACCOUNT_BUSY, PlaybackIssue.classify(httpStatus = 429, errorCode = 0))
        // The owner's provider answers 400 for channels its upstream can't open (other channels play).
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, PlaybackIssue.classify(httpStatus = 400, errorCode = 0))
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, PlaybackIssue.classify(httpStatus = 404, errorCode = 0))
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, PlaybackIssue.classify(httpStatus = 502, errorCode = 0))
        assertEquals(PlaybackIssue.ACCESS_DENIED, PlaybackIssue.classify(httpStatus = 401, errorCode = 0))
        assertEquals(PlaybackIssue.ACCESS_DENIED, PlaybackIssue.classify(httpStatus = 403, errorCode = 0))
    }

    @Test
    fun classifiesPlayerErrorCodes() {
        assertEquals(PlaybackIssue.NO_CONNECTION, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(PlaybackIssue.NO_CONNECTION, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        // Reports 279, 438: Media3's own timeouts ("Detaching surface timed out") are no network trouble.
        assertEquals(PlaybackIssue.UNKNOWN, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_TIMEOUT, played = true))
        assertEquals(PlaybackIssue.UNSUPPORTED_FORMAT, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertEquals(PlaybackIssue.UNSUPPORTED_FORMAT, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals(PlaybackIssue.UNKNOWN, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_UNSPECIFIED))
    }

    @Test
    fun onlyAccountBusyUsesTheLongWait() {
        assertTrue(PlaybackIssue.ACCOUNT_BUSY.longRetry)
        assertFalse(PlaybackIssue.CHANNEL_UNAVAILABLE.longRetry)
        val p = RetryPolicy.accountBusy()
        val delays = generateSequence(0) { it + 1 }.map { p.nextDelay(it) }.takeWhile { it != null }.toList().filterNotNull()
        assertTrue(delays.sum() in 80_000L..120_000L)
    }

    @Test
    fun everyIssueHasFriendlyCopy() {
        PlaybackIssue.entries.forEach { assertTrue(it.title.isNotBlank() && it.body.isNotBlank()) }
    }
}

/** Report #240: a decoder that stops showing frames while the sound (the clock) carries on. */
class FrozenPictureWatchTest {

    @Test
    fun framesThatStopWhileTheClockRunsAreFrozen() {
        val w = FrozenPictureWatch(limitMs = 6_000)
        assertFalse(w.onSample(0, playing = true, framesShown = 10, positionMs = 0))
        assertFalse(w.onSample(5_000, playing = true, framesShown = 10, positionMs = 5_000))
        assertTrue(w.onSample(6_000, playing = true, framesShown = 10, positionMs = 6_000))
    }

    /** Report 499: the pictures were behind the sound and left out; the decoder worked. */
    @Test
    fun picturesLeftOutAreNotAFrozenDecoder() {
        val w = FrozenPictureWatch(limitMs = 6_000)
        for (s in 0..20L) assertFalse(w.onSample(s * 1_000, playing = true, framesShown = 6, positionMs = s * 1_000, leftOut = s * 25))
        assertFalse(w.onSample(25_000, playing = true, framesShown = 6, positionMs = 25_000, leftOut = 500))
        assertTrue("then nothing at all", w.onSample(26_000, playing = true, framesShown = 6, positionMs = 26_000, leftOut = 500))
    }

    @Test
    fun newFramesPauseOrAStoppedClockAreNot() {
        val w = FrozenPictureWatch(limitMs = 6_000)
        w.onSample(0, playing = true, framesShown = 10, positionMs = 0)
        assertFalse(w.onSample(7_000, playing = true, framesShown = 11, positionMs = 7_000)) // a new frame
        assertFalse(w.onSample(14_000, playing = false, framesShown = 11, positionMs = 7_000)) // paused
        w.onSample(20_000, playing = true, framesShown = 11, positionMs = 7_000)
        assertFalse(w.onSample(27_000, playing = true, framesShown = 11, positionMs = 7_500)) // the whole stream stalled: the watchdog's case
    }
}

class OutOfOrderWatchTest {
    @Test
    fun theDecoderOrderFromGitHub170IsCaught() {
        // Fields every 20 ms, delivered as [A, A+20, A+80, A+100, A+40, A+60] (the tablet's decoder in #170).
        val w = OutOfOrderWatch()
        var fired = 0
        for (g in 0 until 100) for (o in longArrayOf(0, 20, 80, 100, 40, 60)) if (w.onFrame((g * 120 + o) * 1_000L)) fired++
        assertEquals(1, fired) // once, not again and again
    }

    @Test
    fun picturesInOrderSeeksAndJumpsAreNot() {
        val w = OutOfOrderWatch()
        var us = 0L
        repeat(2_000) { i ->
            us += 40_000
            // A seek back of 10 s every 5 s, and a jump forward now and then: not the decoder's fault.
            if (i % 125 == 0) us -= 10_000_000
            if (i % 333 == 0) us += 30_000_000
            assertFalse(w.onFrame(us))
        }
    }

    @Test
    fun aFewStrayPicturesAreNot() {
        val w = OutOfOrderWatch()
        var us = 0L
        repeat(1_000) { i ->
            us += 40_000
            assertFalse(w.onFrame(if (i % 50 == 0) us - 80_000 else us)) // one stray picture every 2 s
        }
    }

    /** Discussion #208, report 759: the times its log shows, a switch between whole pictures and fields every 7 s. */
    @Test
    fun aChannelOfWholePicturesAndFieldsIsCaughtByTheWatchForIt() {
        val twenty = OutOfOrderWatch()
        val three = OutOfOrderWatch(limit = 3, windowUs = 30_000_000)
        var fired = 0
        for (g in 0 until 4) {
            val steady = (0L until 72).flatMap { listOf(1_520 + it * 40, 1_520 + it * 40) }
            val change = listOf(4_760L, 4_760, 4_680, 4_680, 4_720, 4_720, 4_880, 4_440, 4_440)
            val fields = (0L until 150).map { 4_900 + it * 20 }
            for (ms in steady + change + fields) {
                assertFalse(twenty.onFrame((g * 7_000 + ms) * 1_000))
                if (three.onFrame((g * 7_000 + ms) * 1_000)) fired++
            }
        }
        assertEquals(1, fired)
    }

    @Test
    fun howManyPlacesTooLateIsMeasured() {
        // Report 506: every fourth picture comes two places too late.
        val w = OutOfOrderWatch()
        var fired = 0
        for (g in 0 until 100) for (o in longArrayOf(40, 80, 0, 120)) if (w.onFrame((g * 160 + o) * 1_000L)) fired++
        assertEquals(1, fired)
        assertEquals(2, w.places)
        w.reset()
        assertEquals(0, w.places)
    }

    /** Reports 681, 682, 698: pictures handed back in blocks the wrong way round are too far off to be put in order. */
    @Test
    fun picturesTooFarOutOfOrderReachTheMost() {
        val w = OutOfOrderWatch()
        var fired = false
        for (g in 0 until 100) for (o in 9 downTo 0) if (w.onFrame((g * 10 + o) * 20_000L)) fired = true
        assertTrue(fired)
        assertEquals(OutOfOrderWatch.MAX_PLACES, w.places)
    }

    @Test
    fun aNewChannelStartsAfresh() {
        val w = OutOfOrderWatch(limit = 3)
        for (us in longArrayOf(0, 80_000, 40_000, 120_000, 100_000, 200_000)) w.onFrame(us)
        w.reset()
        assertFalse(w.onFrame(300_000))
        assertFalse(w.onFrame(260_000))
    }
}

class SentPicturesTest {
    private fun sent(vararg ms: Long) { SentPictures.reset(); ms.forEach { SentPictures.onPicture(it * 1_000) } }

    @Test
    fun timesThatOnlyRiseAreTheStreamsFault() {
        sent(0, 40, 80, 120, 160)
        assertTrue(SentPictures.timesAreWrong)
    }

    @Test
    fun theFieldsOfGitHub170AreTheDecodersFault() {
        sent(0, 20, 80, 100, 40, 60)
        assertFalse(SentPictures.timesAreWrong)
    }

    @Test
    fun aJumpInTheStreamIsNoReorderingAndNothingSentSaysNothing() {
        sent(20_000, 20_040, 10_000, 10_040)
        assertTrue(SentPictures.timesAreWrong)
        sent()
        assertFalse(SentPictures.timesAreWrong)
    }
}

class StallWatchdogTest {

    @Test
    fun bufferingOver20sTriggers() {
        val w = StallWatchdog()
        assertFalse(w.onSample(0, isPlaying = false, isBuffering = true, positionMs = 0))
        assertFalse(w.onSample(19_999, isPlaying = false, isBuffering = true, positionMs = 0))
        assertTrue(w.onSample(20_000, isPlaying = false, isBuffering = true, positionMs = 0))
    }

    /** Reddit (azione1992): "Restart a channel stuck loading after" 5 s restarts it after 5 s. */
    @Test
    fun theStuckTimeFollowsTheSetting() {
        val w = StallWatchdog().apply { bufferingLimitMs = 5_000 }
        assertFalse(w.onSample(0, isPlaying = false, isBuffering = true, positionMs = 0))
        assertFalse(w.onSample(4_999, isPlaying = false, isBuffering = true, positionMs = 0))
        assertTrue(w.onSample(5_000, isPlaying = false, isBuffering = true, positionMs = 0))
    }

    /** GitHub #230: a restart after 5 s threw away what was still loading. */
    @Test
    fun aStreamStillArrivingGetsTheUsualTime() {
        val w = StallWatchdog().apply { bufferingLimitMs = 5_000 }
        for (t in 0..19_000L step 1_000) assertFalse(w.onSample(t, isPlaying = false, isBuffering = true, positionMs = 0, arriving = true))
        assertTrue(w.onSample(20_000, isPlaying = false, isBuffering = true, positionMs = 0, arriving = true))
        assertFalse(w.onSample(21_000, isPlaying = false, isBuffering = true, positionMs = 0, arriving = true))
        assertTrue("nothing arrives any more", w.onSample(27_000, isPlaying = false, isBuffering = true, positionMs = 0))
    }

    @Test
    fun frozenPositionOver10sWhilePlayingTriggers() {
        val w = StallWatchdog()
        assertFalse(w.onSample(0, isPlaying = true, isBuffering = false, positionMs = 5_000))
        assertFalse(w.onSample(9_000, isPlaying = true, isBuffering = false, positionMs = 5_000))
        assertTrue(w.onSample(10_000, isPlaying = true, isBuffering = false, positionMs = 5_000))
    }

    @Test
    fun advancingPositionNeverTriggers() {
        val w = StallWatchdog()
        for (t in 0..60_000 step 1_000) assertFalse(w.onSample(t.toLong(), isPlaying = true, isBuffering = false, positionMs = t.toLong()))
    }

    @Test
    fun pausedNeverTriggers() {
        val w = StallWatchdog()
        for (t in 0..60_000 step 1_000) assertFalse(w.onSample(t.toLong(), isPlaying = false, isBuffering = false, positionMs = 42))
    }

    @Test
    fun resetClearsTimers() {
        val w = StallWatchdog()
        w.onSample(0, isPlaying = false, isBuffering = true, positionMs = 0)
        w.reset()
        assertFalse(w.onSample(20_000, isPlaying = false, isBuffering = true, positionMs = 0))
    }

    @Test
    fun triggeringRestartsTheClock() {
        val w = StallWatchdog()
        w.onSample(0, isPlaying = false, isBuffering = true, positionMs = 0)
        assertTrue(w.onSample(20_000, isPlaying = false, isBuffering = true, positionMs = 0))
        assertFalse(w.onSample(21_000, isPlaying = false, isBuffering = true, positionMs = 0))
    }
}

class StreamTypeTest {

    @Test
    fun mimeFromUrlExtension() {
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamType.mimeFromUrl("https://h/live/u/p/6775.m3u8"))
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamType.mimeFromUrl("https://h/index.M3U8?token=abc"))
        assertEquals(MimeTypes.APPLICATION_MPD, StreamType.mimeFromUrl("https://h/manifest.mpd"))
        assertNull(StreamType.mimeFromUrl("http://h/live/u/p/1.ts"))
        assertNull(StreamType.mimeFromUrl("http://h/stream"))
    }

    /** Report #234: live links are opened with no length; files keep theirs for seeking. */
    @Test
    fun liveLinksHaveNoLengthToBelieve() {
        assertTrue(StreamType.lengthIsMadeUp("http://h:8080/u/p/1203"))
        assertTrue(StreamType.lengthIsMadeUp("http://h/live/u/p/1203.ts?token=a.mp4"))
        assertTrue(StreamType.lengthIsMadeUp("https://h/index.m3u8"))
        assertTrue(StreamType.lengthIsMadeUp("stalker://5/live?cmd=ffrt%20http://x/ch/1"))
        assertFalse(StreamType.lengthIsMadeUp("http://h/movie/u/p/77.MKV"))
        assertFalse(StreamType.lengthIsMadeUp("https://h/films/a.mp4?sig=1"))
        assertFalse(StreamType.lengthIsMadeUp("file:///data/user/0/app.tiviate/files/rec/1.ts"))
        assertFalse(StreamType.lengthIsMadeUp("content://media/external/video/5"))
    }

    @Test
    fun looksLikeHlsChecksPlaylistHeader() {
        assertTrue(StreamType.looksLikeHls("﻿#EXTM3U\n#EXT-X-VERSION:4".toByteArray()))
        assertTrue(StreamType.looksLikeHls("  #EXTM3U".toByteArray()))
        assertFalse(StreamType.looksLikeHls(byteArrayOf(0x47, 0x40, 0x11, 0x10)))
    }
}

class ReconnectorTest {

    private val scheduled = mutableListOf<Long>()
    private var gaveUp: PlaybackIssue? = null
    private val r = Reconnector(
        watchdog = StallWatchdog(bufferingLimitMs = 20_000),
        schedule = { delay, _ -> scheduled += delay },
        giveUp = { issue, _ -> gaveUp = issue },
    )

    /** Feeds one buffering sample per second, firing each scheduled reconnect as the engine would. */
    private fun bufferFor(seconds: Int, startMs: Long = 0) {
        var pendingUntil: Long? = null
        for (s in 0..seconds) {
            val now = startMs + s * 1_000L
            if (pendingUntil != null && now >= pendingUntil) {
                pendingUntil = null
                r.onStarted()
            }
            val before = scheduled.size
            r.onSample(now, isPlaying = false, isBuffering = true, positionMs = 0)
            if (scheduled.size > before) pendingUntil = now + scheduled.last()
        }
    }

    @Test
    fun aStreamThatNeverSendsDataEndsInTheErrorCard() {
        bufferFor(seconds = 300)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), scheduled)
        assertEquals(PlaybackIssue.NO_CONNECTION, gaveUp)
    }

    @Test
    fun errorsAndStallsShareOneBudget() {
        repeat(4) { r.onIssue(PlaybackIssue.NO_CONNECTION, null); r.onStarted() }
        bufferFor(seconds = 25) // one stall: the fifth and last reconnect
        assertNull(gaveUp)
        r.onIssue(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, gaveUp)
    }

    @Test
    fun playingAgainRestoresTheFullBudget() {
        repeat(5) { r.onIssue(PlaybackIssue.NO_CONNECTION, null); r.onStarted() }
        r.onPlaying()
        r.onIssue(PlaybackIssue.NO_CONNECTION, null)
        assertNull(gaveUp)
        assertEquals(1_000L, scheduled.last())
    }

    /** TOX3 report (#70, "playback often freezes"): a playing channel answered "not found" for a while and was given up after two tries. */
    @Test
    fun aChannelThatWasPlayingGetsTheFullBudgetWhenTheServerSaysNotFound() {
        repeat(5) { r.onIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, null, played = true); r.onStarted() }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), scheduled)
        assertNull(gaveUp)
        r.onIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, null, played = true)
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, gaveUp)
    }

    @Test
    fun aChannelThatNeverPlayedStillGivesUpSoonWhenNotFound() {
        repeat(2) { r.onIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, null); r.onStarted() }
        r.onIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, null)
        assertEquals(listOf(1_000L, 3_000L), scheduled)
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, gaveUp)
    }

    @Test
    fun aStandInLinkGivesUpAtItsFirstFailureUntilItHasPlayed() {
        r.quick = true
        r.onIssue(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, gaveUp)
        assertEquals("no reconnect for a copy that never played", emptyList<Long>(), scheduled)

        gaveUp = null
        r.quick = true
        r.onPlaying()
        r.onIssue(PlaybackIssue.NO_CONNECTION, null)
        assertNull("once it has played it gets the normal budget", gaveUp)
        assertEquals(listOf(1_000L), scheduled)

        r.quick = true
        r.reset()
        assertFalse(r.quick)
    }
}

class FormatFallbackTest {

    @Test
    fun tsAndHlsLinksSwapKeepingTheQuery() {
        assertEquals("http://h/live/u/p/42.m3u8", StreamFallback.otherFormat("http://h/live/u/p/42.ts"))
        assertEquals("http://h/live/u/p/42.ts", StreamFallback.otherFormat("http://h/live/u/p/42.m3u8"))
        assertEquals("http://h/a/42.m3u8?token=x", StreamFallback.otherFormat("http://h/a/42.ts?token=x"))
        assertNull("no known extension", StreamFallback.otherFormat("http://h/play/42"))
        assertNull(StreamFallback.otherFormat("http://h/movie.mp4"))
    }

    @Test
    fun onlyFormatProblemsTryTheOtherFormatAndOnlyOnce() {
        assertTrue(StreamFallback.worthTrying(PlaybackIssue.CHANNEL_UNAVAILABLE, alreadyTried = false))
        assertTrue(StreamFallback.worthTrying(PlaybackIssue.UNSUPPORTED_FORMAT, alreadyTried = false))
        assertTrue(StreamFallback.worthTrying(PlaybackIssue.UNKNOWN, alreadyTried = false))
        assertFalse("once per channel", StreamFallback.worthTrying(PlaybackIssue.CHANNEL_UNAVAILABLE, alreadyTried = true))
        assertFalse(StreamFallback.worthTrying(PlaybackIssue.ACCOUNT_BUSY, alreadyTried = false))
        assertFalse(StreamFallback.worthTrying(PlaybackIssue.ACCESS_DENIED, alreadyTried = false))
        assertFalse(StreamFallback.worthTrying(PlaybackIssue.NO_CONNECTION, alreadyTried = false))
    }

    /** GitHub #31: an archive's next form can be on another server, so a "denied" from the first says nothing about it. */
    @Test
    fun anArchivesNextFormIsTriedWhateverTheFirstAnswered() {
        assertTrue(StreamFallback.nextFormWorthTrying(PlaybackIssue.ACCESS_DENIED))
        assertTrue(StreamFallback.nextFormWorthTrying(PlaybackIssue.NO_CONNECTION))
        assertTrue(StreamFallback.nextFormWorthTrying(PlaybackIssue.CHANNEL_UNAVAILABLE))
        assertTrue(StreamFallback.nextFormWorthTrying(PlaybackIssue.UNKNOWN))
        assertFalse("a busy account stays busy", StreamFallback.nextFormWorthTrying(PlaybackIssue.ACCOUNT_BUSY))
    }
}

/** Which decoder a stall with the stream downloaded is in, with the counts of the reports. */
class StuckDecoderTest {
    @Test
    fun onlyADecoderThatGaveNothingIsStuck() {
        assertNull("526: both gave out what they took in", stuckDecoder(1499, 1498, 1405, 1403, deviceSound = false))
        assertNull("557: Dolby sound that had played for 12 s", stuckDecoder(1756, 991, 383, 378, deviceSound = true))
        assertNull("553: the pictures came too late", stuckDecoder(2396, 9, 349, 317, deviceSound = false))
        assertNull("nothing reached the picture's decoder", stuckDecoder(0, 0, 40, 28, deviceSound = false))
        assertEquals("500: the picture waits for the sound", StuckDecoder.SOUND, stuckDecoder(29, 1, 10, 0, deviceSound = false))
        assertEquals("500, MP2: own sound decoder, and it played", StuckDecoder.SOUND, stuckDecoder(67, 0, 53, 20, deviceSound = true))
        assertEquals("544", StuckDecoder.PICTURE, stuckDecoder(220, 0, 35, 23, deviceSound = false))
    }
}

/** A picture that jerks (Reddit, ex58). */
class PicturesBeforeStartTest {
    @Test
    fun aDecoderThatOnlyGivesPicturesFromBeforeTheStartIsNotToBlame() {
        assertTrue("report 675", picturesBeforeStart(taken = 249, shown = 1, leftOut = 248))
        assertFalse("a decoder that froze after a second", picturesBeforeStart(taken = 249, shown = 25, leftOut = 200))
        assertFalse("one that gives nothing", picturesBeforeStart(taken = 249, shown = 0, leftOut = 0))
        assertFalse("too few to tell", picturesBeforeStart(taken = 8, shown = 0, leftOut = 8))
    }
}

class JerkWatchTest {
    /** Pictures a second shown and left out, sampled each second; the second at which the watch says so, or null. */
    private fun jerksAfter(shown: Int, late: Int, seconds: Int = 60, playing: (Int) -> Boolean = { true }): Int? {
        val watch = JerkWatch()
        return (0..seconds).firstOrNull { watch.onSample(it * 1_000L, playing(it), it * shown.toLong(), it * late.toLong()) }
    }

    @Test
    fun soundFarBehindItsPictureIsNoticed() {
        assertEquals("report 874: 919 left out, none played, nothing loaded", true, soundFarBehind(0, 919, 0))
        assertEquals("the sound before the start of an HLS part, the rest is loaded", false, soundFarBehind(0, 300, 6_000))
        assertEquals("it plays", false, soundFarBehind(40, 300, 0))
        assertEquals("a second or two at the start", false, soundFarBehind(0, 60, 0))
    }

    @Test
    fun aPictureThatJerksIsNoticedOnce() {
        assertEquals("7 of 60 pictures shown, as on ex58's TV", 20, jerksAfter(shown = 7, late = 53))
        assertEquals("every picture shown", null, jerksAfter(shown = 50, late = 0))
        assertEquals("one now and then", null, jerksAfter(shown = 48, late = 2))
        assertEquals("the stream stops every 8 s: the provider, not the picture", null, jerksAfter(shown = 30, late = 30) { it % 8 != 0 })
        val watch = JerkWatch()
        assertEquals("once for a channel", 1, (0..120).count { watch.onSample(it * 1_000L, true, it * 7L, it * 53L) })
    }
}

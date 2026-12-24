package app.tiviate.player

import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import app.tiviate.data.AppSettings
import app.tiviate.data.sync.HttpClients
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrackPicksTest {

    /** GitHub #172 (351740531): a channel's subtitle choice (here: off) is still there for the next engine, as after a restart. */
    @Test
    fun aChannelsPickComesBackAfterARestart() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val first = Media3Engine(context, HttpClients.create(), AppSettings())
        first.play("https://cdn.example/live.m3u8", emptyMap(), "Tiviate", "news.one")
        first.selectText(null)
        first.release()
        val second = Media3Engine(context, HttpClients.create(), AppSettings())
        @Suppress("UNCHECKED_CAST")
        val picks = Media3Engine::class.java.getDeclaredField("textPicks").apply { isAccessible = true }.get(second) as Map<String, Any?>
        assertTrue("the channel has a pick", picks.containsKey("news.one"))
        assertNull("and it is: off", picks["news.one"])
        second.release()
    }

    @Test
    fun aPickIsStoredAsOneLineAndReadBack() {
        val pick = Media3Engine.TextPick("yue", "Cantonese", "aac:2")
        assertEquals(pick, Media3Engine.TextPick.decode(pick.encode()))
        assertEquals(Media3Engine.TextPick(null, "CC1", ""), Media3Engine.TextPick.decode(Media3Engine.TextPick(null, "CC1").encode()))
        assertNull("an empty line is subtitles off", Media3Engine.TextPick.decode(""))
        assertNull(Media3Engine.TextPick.decode("not a pick"))
    }

    /** GitHub #174 (zzq12345): the retry asks without "ExoPlayerLib", and only when the bytes weren't readable. */
    @Test
    fun theRetryAgentLeavesOutExoPlayerLib() {
        assertEquals("Tiviate/0.9.23 (Linux; Android 11)", EXO_AGENT.replace("Tiviate/0.9.23 (Linux; Android 11) ExoPlayerLib/1.11.1", "").trim())
        assertFalse("a viewer's own User-Agent has nothing to leave out", EXO_AGENT.containsMatchIn("VLC/3.0.20 LibVLC/3.0.20"))
        assertTrue(unreadable(PlaybackException("page", null, PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED)))
        assertFalse(unreadable(PlaybackException("403", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)))
    }
}

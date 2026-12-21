package app.tiviate.data.ai

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** AI subtitles and the kept conversation: the pieces that don't need a TV. */
@RunWith(RobolectricTestRunner::class)
class AiSubtitlesTest {

    @Test
    fun soundBecomesSixSecondsOfMonoSpeechInAWavFile() {
        LiveCaptions.flush(48_000, 2, C.ENCODING_PCM_16BIT)
        // One second of 48 kHz stereo: 48,000 frames, a tone on both sides.
        val second = ByteBuffer.allocate(48_000 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(48_000) { i -> val v = (Math.sin(i / 10.0) * 8000).toInt().toShort(); second.putShort(v); second.putShort(v) }
        second.flip()
        LiveCaptions.handleBuffer(second)
        val wav = LiveCaptions.wav(ByteArray(32_000))
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(44 + 32_000, wav.size)
        // 16 kHz mono 16-bit in the header.
        assertEquals(16_000, ByteBuffer.wrap(wav, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(1, ByteBuffer.wrap(wav, 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
        LiveCaptions.clear()
    }

    @Test
    fun languagesAreNamedForTheTranslation() {
        assertEquals("German", SubtitleTranslator.languageName("de"))
        assertEquals("Portuguese (Brazil)", SubtitleTranslator.languageName("pt-BR"))
        assertTrue(SubtitleTranslator.systemFor("German").contains("into German"))
    }

    @Test
    fun speechModelsForTheServicesThatHaveOne() {
        assertEquals("whisper-1", speechModelFor(app.tiviate.data.AppSettings(aiService = AiService.OPENAI)))
        assertEquals("whisper-large-v3-turbo", speechModelFor(app.tiviate.data.AppSettings(aiService = AiService.GROQ)))
        assertEquals(null, speechModelFor(app.tiviate.data.AppSettings(aiService = AiService.CLAUDE)))
        assertEquals("mine", speechModelFor(app.tiviate.data.AppSettings(aiService = AiService.OTHER, aiSpeechModel = "mine")))
    }

    @Test
    fun aKeptConversationCarriesOnWithEachService() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            val address = server.url("/v1").toString().trimEnd('/')
            val earlier = JSONArray().put(JSONObject().put("role", "user").put("content", "hello")).put(JSONObject().put("role", "assistant").put("content", "hi"))
            server.enqueue(MockResponse().setBody("""{"stop_reason":"end_turn","content":[{"type":"text","text":"again"}]}"""))
            val claude = ClaudeChat(OkHttpClient(), "k", "claude-haiku-5-5", "s", emptyList(), address, JSONArray(earlier.toString()))
            claude.ask("and now?")
            val sent = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals(3, sent.getJSONArray("messages").length())
            assertTrue("no tools for a plain chat", !sent.has("tools"))
            assertEquals(4, claude.history().length())

            server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"content":"again"}}]}"""))
            val openai = OpenAiChat(OkHttpClient(), "k", "m", "system words", emptyList(), address, JSONArray(earlier.toString()))
            openai.ask("and now?")
            val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
            assertEquals("system", messages.getJSONObject(0).getString("role"))
            assertEquals(4, messages.length())
            assertEquals("the system message isn't kept", "user", openai.history().getJSONObject(0).getString("role"))
        } finally {
            server.shutdown()
        }
    }
}

package app.tiviate.data.ai

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import app.tiviate.AppGraph
import app.tiviate.data.EventLog
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Live subtitles from the sound (owner, 21 Dec 2026; a test feature, Settings → AI assistant, off by default). While on,
 * the player hands a copy of its sound here (a TeeAudioProcessor, added only then): it is folded to mono 16 kHz, and every
 * [CHUNK_SECONDS] seconds sent to the service's speech-to-text (OpenAI's format, /audio/transcriptions). The words show
 * as subtitles a few seconds behind the speech, translated as well when "Translate subtitles with AI" is on.
 *
 * Claude has no speech-to-text, so it works with OpenAI, Groq or another service that offers it. The playback thread
 * only copies samples; folding and sending happen elsewhere.
 */
@UnstableApi
object LiveCaptions : TeeAudioProcessor.AudioBufferSink {
    @Volatile var graph: AppGraph? = null

    private val _text = MutableStateFlow<String?>(null)
    /** The words of the last piece of speech (null: nothing yet, or quiet for a while). */
    val text: StateFlow<String?> = _text

    private const val CHUNK_SECONDS = 6
    private const val OUT_RATE = 16_000
    private const val CHUNK_BYTES = OUT_RATE * 2 * CHUNK_SECONDS

    private val lock = Any()
    private val pcm = ByteArrayOutputStream(CHUNK_BYTES * 2)
    private var rate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var pos = 0.0
    private var acc = 0.0
    private var accN = 0
    @Volatile private var sending = false
    @Volatile private var pausedUntil = 0L
    @Volatile private var shownAt = 0L

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = synchronized(lock) {
        rate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        pcm.reset()
        pos = 0.0
        acc = 0.0
        accN = 0
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val chunk = synchronized(lock) {
            val bytes = when (encoding) { C.ENCODING_PCM_16BIT -> 2; C.ENCODING_PCM_FLOAT -> 4; else -> return }
            if (rate <= 0 || channels <= 0) return
            val frames = b.remaining() / (bytes * channels)
            val ratio = rate.toDouble() / OUT_RATE
            repeat(frames) {
                var sum = 0.0
                repeat(channels) { sum += if (bytes == 2) b.short / 32768.0 else b.float.toDouble() }
                // A box filter on the way down: the average of the samples each output sample stands for.
                acc += sum / channels
                accN++
                pos += 1.0
                if (pos >= ratio) {
                    pos -= ratio
                    val v = ((acc / accN).coerceIn(-1.0, 1.0) * 32767).toInt()
                    acc = 0.0
                    accN = 0
                    pcm.write(v and 0xff)
                    pcm.write((v shr 8) and 0xff)
                }
            }
            when {
                pcm.size() < CHUNK_BYTES -> null
                // The service is still on the last piece: keep at most two more, then start afresh (never fall behind).
                sending && pcm.size() < CHUNK_BYTES * 3 -> null
                sending -> { pcm.reset(); null }
                else -> pcm.toByteArray().also { pcm.reset() }
            }
        } ?: return
        if (System.currentTimeMillis() >= pausedUntil) send(chunk)
    }

    private fun send(samples: ByteArray) {
        val g = graph ?: return
        sending = true
        g.appScope.launch(Dispatchers.IO) {
            try {
                val words = transcribe(g, wav(samples)).trim()
                if (words.isNotEmpty()) {
                    _text.value = words
                    shownAt = System.currentTimeMillis()
                    val s = g.settings.settings.first()
                    if (s.aiSubtitles) g.subtitleTranslator.onCues(words)
                    // Gone after a quiet while: the last words don't stay on a silent picture.
                    val mine = shownAt
                    delay(CHUNK_SECONDS * 1_500L)
                    if (shownAt == mine) { _text.value = null; if (s.aiSubtitles) g.subtitleTranslator.onCues(null) }
                }
            } catch (e: AiException) {
                pausedUntil = System.currentTimeMillis() + 60_000
                EventLog.note("Assistant", "live subtitles: ${e.kind} ${e.detail.take(120)}")
            } catch (e: Exception) {
                pausedUntil = System.currentTimeMillis() + 60_000
                EventLog.note("Assistant", "live subtitles failed: ${e.javaClass.simpleName}")
            } finally {
                sending = false
            }
        }
    }

    fun clear() = synchronized(lock) {
        pcm.reset()
        _text.value = null
    }


    private suspend fun transcribe(g: AppGraph, wav: ByteArray): String {
        val s = g.settings.settings.first()
        if (s.aiService == AiService.OFF) throw AiException(AiException.Kind.KEY, "No AI service chosen")
        if (s.aiService.isClaude) throw AiException(AiException.Kind.MODEL, "Claude has no speech-to-text")
        val model = speechModelFor(s) ?: throw AiException(AiException.Kind.MODEL, "No speech model")
        val address = (s.aiAddress?.ifBlank { null } ?: s.aiService.address ?: throw AiException(AiException.Kind.OTHER, "No address")).trimEnd('/')
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        val request = Request.Builder().url(aiUrl(address, "audio/transcriptions"))
            .apply { if (!s.aiKey.isNullOrBlank()) header("Authorization", "Bearer ${s.aiKey}") }
            .post(body).build()
        val http = g.http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
        return http.newCall(request).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (!r.isSuccessful) throw failure(r.code, json, text)
            json?.optString("text").orEmpty()
        }
    }

    /** 16-bit mono PCM at [OUT_RATE] in a WAV file. */
    internal fun wav(samples: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(44 + samples.size)
        fun int(v: Int) = repeat(4) { out.write((v shr (8 * it)) and 0xff) }
        fun short(v: Int) = repeat(2) { out.write((v shr (8 * it)) and 0xff) }
        out.write("RIFF".toByteArray()); int(36 + samples.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); int(16); short(1); short(1); int(OUT_RATE); int(OUT_RATE * 2); short(2); short(16)
        out.write("data".toByteArray()); int(samples.size); out.write(samples)
        return out.toByteArray()
    }
}

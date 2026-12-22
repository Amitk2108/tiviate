package app.tiviate.data.ai

import android.util.LruCache
import app.tiviate.AppGraph
import app.tiviate.data.EventLog
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * AI subtitles (owner, 21 Dec 2026; Settings → AI assistant → "Translate subtitles with AI", off by default): each text
 * subtitle line the player shows is translated by the viewer's AI service and shown in its place. One short question per
 * new line (lines seen before come from memory); a failing service leaves the original lines for a minute, then tries again.
 * Subtitles sent as pictures can't be read, so they stay as they are.
 */
class SubtitleTranslator(private val graph: AppGraph, private val clock: () -> Long = System::currentTimeMillis) {
    private val _text = MutableStateFlow<String?>(null)
    /** The line to show now (translated, or the original while it is being translated or when that failed). */
    val text: StateFlow<String?> = _text

    private val _original = MutableStateFlow<String?>(null)
    /** The line as the channel sends it, for "Show the original above the translation" (discussion #175). */
    val original: StateFlow<String?> = _original

    private val cache = LruCache<String, String>(400)
    private var job: Job? = null
    private var current: String? = null
    private var pausedUntil = 0L

    /** From the player, on its thread, each time the subtitle lines change ([lines] null: none shown). */
    fun onCues(lines: String?) {
        // The player repeats a line while it shows; starting its translation again each time, a service slower than the
        // repeats never answered (discussion #175).
        if (lines == current) return
        current = lines
        _original.value = lines?.takeIf { it.isNotBlank() }
        job?.cancel()
        if (lines.isNullOrBlank()) { _text.value = null; return }
        cache.get(lines)?.let { _text.value = it; return }
        // The original until the translation is back: a line never waits empty.
        _text.value = lines
        if (clock() < pausedUntil) return
        job = graph.appScope.launch(Dispatchers.IO) {
            val translated = runCatching { translate(lines) }.getOrElse { e ->
                pausedUntil = clock() + 60_000
                EventLog.note("Assistant", "subtitle translation failed: ${(e as? AiException)?.kind ?: e.javaClass.simpleName}")
                null
            } ?: return@launch
            cache.put(lines, translated)
            if (current == lines) _text.value = translated
        }
    }

    fun clear() {
        job?.cancel()
        current = null
        _original.value = null
        _text.value = null
    }

    private suspend fun translate(lines: String): String {
        val s = graph.settings.settings.first()
        val tag = s.aiSubtitleLanguage ?: app.tiviate.ui.I18n.current
        val chat = newChat(graph.http, s, systemFor(languageName(tag)), emptyList())
        return when (val reply = chat.ask(lines)) {
            is AiReply.Done -> reply.text.ifBlank { lines }
            is AiReply.Tools -> lines
        }
    }

    companion object {
        internal fun systemFor(language: String) =
            "You translate TV subtitles into $language. Reply with only the translation of the text the user sends, keeping its line breaks, " +
                "with no notes, quotes or explanations. If it is already in $language, reply with it unchanged."

        /** "pt-BR" → "Portuguese (Brazil)", "de" → "German". */
        internal fun languageName(tag: String): String {
            val l = Locale.forLanguageTag(tag)
            val name = l.getDisplayLanguage(Locale.ENGLISH).ifBlank { tag }
            return if (l.country.isNotEmpty()) "$name (${l.getDisplayCountry(Locale.ENGLISH)})" else name
        }
    }
}

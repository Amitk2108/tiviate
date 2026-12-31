package app.tiviate.player

import app.tiviate.data.EventLog
import app.tiviate.data.record.Hls
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Keeps a live HLS list growing when its link only leads to it (a redirect). Media3 refreshes such a list where it was
 * found at the start, and that address can stop after a while: GitHub #238, every channel stopped 330 seconds after it
 * started, and the same link played again at once. When the list there fails, or hasn't grown for two segments, the
 * channel's own link is asked again, as other players do each time. A list that keeps growing sees no extra request.
 * It also keeps one numbering for a list whose servers number it differently ([Hls.Numbering]): Media3 goes by the numbers alone.
 * And a clock that only a later answer has is left out: Media3 then placed the new parts at that time, 56 years after the
 * ones before (report 661: "1798307989342 ms buffered", and nothing played).
 * shortcut: only a list the link leads to directly; not one named by a master list, whose own address would have to be asked again.
 */
internal class LiveListInterceptor(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) : Interceptor {
    private class LiveList(val link: HttpUrl, var at: HttpUrl) {
        var text = ""
        var grewAtMs = 0L
        var askedAtMs: Long? = null
        var told = false
    }

    /** By the address Media3 refreshes. */
    private val lists = ConcurrentHashMap<HttpUrl, LiveList>()
    private class First(val clock: Boolean) { val numbering = Hls.Numbering() }
    private val firsts = ConcurrentHashMap<HttpUrl, First>()
    @Volatile private var toldNumbers = false

    override fun intercept(chain: Interceptor.Chain): Response = numbered(chain.request().url, answer(chain))

    /** The live list in the numbering it had at first, with a clock only when it had one then. */
    private fun numbered(asked: HttpUrl, response: Response): Response {
        if (!response.isSuccessful || !isList(response)) return response
        val (same, text) = whole(response)
        val number = SEQUENCE.find(text)?.groups?.get(1) ?: return same
        val first = number.value.toLongOrNull() ?: return same
        // It may be asked for again at this link (a list named by a master list) or where the link led (the channel's own).
        val kept = firsts[asked] ?: First(CLOCK.containsMatchIn(text)).also { firsts[asked] = it; firsts[response.request.url] = it }
        val shift = if (NUMBERS_MATTER.any { it in text }) 0L else synchronized(kept) {
            kept.numbering.shift(first, text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it[0] != '#' }.toList())
        }
        var list = text
        if (shift != 0L && first + shift >= 0) {
            list = list.replaceRange(number.range, (first + shift).toString())
            if (!toldNumbers) {
                toldNumbers = true
                EventLog.note("Player", "The live list came numbered differently ($first for ${first + shift}): kept to its first numbers")
            }
        }
        if (!kept.clock) list = list.replace(CLOCK, "")
        return if (list == text) same else same.newBuilder().body(list.toResponseBody(same.body.contentType())).build()
    }

    private fun answer(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val list = lists[request.url] ?: return chain.proceed(request).also { first ->
            val final = first.request.url
            if (final != request.url && first.isSuccessful && isList(first)) lists[final] = LiveList(request.url, final).also { it.grewAtMs = clock() }
        }
        var failure: IOException? = null
        // Read whole (a list is small): the call must be over before the link can be asked.
        val now = try { whole(chain.proceed(request.newBuilder().url(list.at).build())) } catch (e: IOException) { failure = e; null }
        if (now != null && now.first.isSuccessful && place(now.second) != place(list.text)) {
            list.text = now.second
            list.grewAtMs = clock()
            return now.first
        }
        val segmentMs = (TARGET.find(list.text)?.groupValues?.get(1)?.toLongOrNull() ?: 6).coerceIn(2, 20) * 1_000
        val still = clock() - list.grewAtMs
        val asked = list.askedAtMs
        val ask = !chain.call().isCanceled() && (now?.first?.isSuccessful != true || still >= 2 * segmentMs) && (asked == null || clock() - asked >= segmentMs)
        if (ask) {
            list.askedAtMs = clock()
            val again = try { whole(chain.proceed(request.newBuilder().url(list.link).build())) } catch (_: IOException) { null }
            val newer = again != null && again.first.isSuccessful && again.second.startsWith(HEAD) && place(again.second) != place(list.text)
            if (!list.told) {
                list.told = true
                val why = failure?.javaClass?.simpleName ?: now?.first?.takeIf { !it.isSuccessful }?.let { "HTTP ${it.code}" } ?: "nothing new for ${still / 1000} s"
                EventLog.note("Player", "The live list stopped growing where the channel's link led ($why): asked the link again, " + if (newer) "and it goes on" else "nothing newer (${again?.first?.code ?: "no answer"})")
            }
            if (newer) {
                list.at = again!!.first.request.url
                list.text = again.second
                list.grewAtMs = clock()
                return again.first
            }
        }
        return now?.first ?: throw failure!!
    }

    private fun isList(response: Response): Boolean = runCatching {
        response.body.source().peek().let { it.request(HEAD.length.toLong()) && it.readUtf8(HEAD.length.toLong()) == HEAD }
    }.getOrDefault(false)

    /** The answer with its body read, and that body. */
    private fun whole(response: Response): Pair<Response, String> {
        val type = response.body.contentType()
        val bytes = response.use { it.body.bytes() }
        return response.newBuilder().body(bytes.toResponseBody(type)).build() to bytes.decodeToString()
    }

    /** How far a list has come: its first segment's number and how many it names. (Its addresses may change without a new segment.) */
    private fun place(text: String) = (SEQUENCE.find(text)?.value ?: text) to text.split("#EXTINF").size

    private companion object {
        const val HEAD = "#EXTM3U"
        val TARGET = Regex("#EXT-X-TARGETDURATION:(\\d+)")
        val SEQUENCE = Regex("#EXT-X-MEDIA-SEQUENCE:(\\d+)")
        val CLOCK = Regex("#EXT-X-PROGRAM-DATE-TIME:[^\\r\\n]*[\\r\\n]*")
        /** A film's list never changes; keys can depend on the numbers; low-latency lists are asked for by number. */
        val NUMBERS_MATTER = listOf("#EXT-X-ENDLIST", "#EXT-X-KEY", "#EXT-X-SKIP", "#EXT-X-PART", "#EXT-X-SERVER-CONTROL")
    }
}

package app.tiviate.core.meta

import okio.BufferedSource

/** A part of an episode, in ms from its start. */
data class Segment(val startMs: Long, val endMs: Long)

/** An episode's intro, recap and end credits, as IntroDB (introdb.app) has them; null: nobody has timed that part yet. */
data class EpisodeSegments(val intro: Segment?, val recap: Segment?, val outro: Segment?)

/** IntroDB's `GET /segments` answer. */
object IntroDbJson {
    fun segments(src: BufferedSource): EpisodeSegments {
        val r = reader(src)
        var intro: Segment? = null
        var recap: Segment? = null
        var outro: Segment? = null
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "intro" -> intro = segment(r)
                "recap" -> recap = segment(r)
                "outro" -> outro = segment(r)
                else -> r.skipValue()
            }
        }
        r.endObject()
        return EpisodeSegments(intro, recap, outro)
    }

    /** A segment object (null for JSON null or one that ends before it starts); ms, else seconds. */
    private fun segment(r: com.squareup.moshi.JsonReader): Segment? {
        var startMs: Long? = null
        var endMs: Long? = null
        var startSec: Long? = null
        var endSec: Long? = null
        obj(r) { name ->
            when (name) {
                "start_ms" -> { startMs = long(r); true }
                "end_ms" -> { endMs = long(r); true }
                "start_sec" -> { startSec = long(r); true }
                "end_sec" -> { endSec = long(r); true }
                else -> false
            }
        }
        val start = startMs ?: startSec?.times(1000) ?: return null
        val end = endMs ?: endSec?.times(1000) ?: return null
        return Segment(start, end).takeIf { start >= 0 && end > start }
    }
}

enum class SkipKind { INTRO, RECAP, CREDITS }

/** A button to show now: Skip intro / Skip recap seek to [toMs]; at the credits, Next episode. */
data class SkipOffer(val kind: SkipKind, val toMs: Long)

/**
 * What the film player offers at [atMs]. The viewer's own "Intro ends here" ([manualIntroEndMs], from the start) wins
 * over IntroDB's intro; the skip goes away a second before the part ends, the credits' offer stays until they end.
 */
fun skipOffer(atMs: Long, manualIntroEndMs: Long?, s: EpisodeSegments?): SkipOffer? {
    val intro = manualIntroEndMs?.let { Segment(0, it) } ?: s?.intro
    fun before(seg: Segment?) = seg != null && atMs >= seg.startMs && atMs < seg.endMs - 1_000
    val outro = s?.outro
    return when {
        before(intro) -> SkipOffer(SkipKind.INTRO, intro!!.endMs)
        before(s?.recap) -> SkipOffer(SkipKind.RECAP, s!!.recap!!.endMs)
        outro != null && atMs >= outro.startMs && atMs < outro.endMs -> SkipOffer(SkipKind.CREDITS, outro.endMs)
        else -> null
    }
}

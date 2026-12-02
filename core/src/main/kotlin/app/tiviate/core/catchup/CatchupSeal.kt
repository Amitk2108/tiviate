package app.tiviate.core.catchup

/**
 * A catch-up stream is a recording, but providers hand it over as a live list (no `#EXT-X-ENDLIST`)
 * for a couple of hours. Without the end tag the player treats it as live: the seek bar holds only
 * the last few minutes and the programme never ends. [seal] appends the tag the playlist is missing.
 */
object CatchupSeal {

    /** True when [text] is a playlist that says it is live but is really a recording. */
    fun isSealable(text: String): Boolean = text.contains("#EXTM3U") && !text.contains("#EXT-X-ENDLIST")

    /** The playlist with its end tag added (unchanged when it already has one or is no playlist). */
    fun seal(text: String): String = if (isSealable(text)) text.trimEnd() + "\n#EXT-X-ENDLIST\n" else text
}

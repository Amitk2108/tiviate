package app.tiviate.core.m3u

/**
 * GitHub #220: a Dropbox share link ("…/playlist.m3u?dl=0") answers with Dropbox's web page, not the file; "dl=1" asks for
 * the file itself. Other links are returned as they are.
 */
object ShareLinks {
    private val DROPBOX = Regex("""^https?://(www\.)?dropbox\.com/""", RegexOption.IGNORE_CASE)
    private val DL = Regex("""([?&])dl=0(?=&|$)""")

    fun direct(url: String): String = when {
        !DROPBOX.containsMatchIn(url) -> url
        DL.containsMatchIn(url) -> DL.replace(url) { "${it.groupValues[1]}dl=1" }
        "dl=1" in url || "raw=1" in url -> url
        '?' in url -> "$url&dl=1"
        else -> "$url?dl=1"
    }
}

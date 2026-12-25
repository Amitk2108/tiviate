package app.tiviate.core.match

import app.tiviate.core.match.SportsDetector.fold

/**
 * Providers' event channels ("LIVE EVENTS", "PPV"…): numbered channels renamed after the game they carry, mostly without a
 * guide (Reddit, flchamp89). An idle one keeps a bare name ("PPV 07") or says so ("NO EVENT").
 */
object EventChannels {
    private val GROUPS = listOf("event", "events", "evento", "eventos", "evenement", "evenements", "ppv", "pay per view").map(::fold)
    private val PLACEHOLDERS = listOf("no event", "no events", "off air", "offline", "tba", "to be announced", "coming soon", "no stream").map(::fold)
    /** Words every event channel's name has, whatever it carries. */
    private val NOISE = setOf("ppv", "event", "events", "evento", "eventos", "live", "channel", "ch", "hd", "fhd", "sd", "uhd", "backup", "en", "vivo")
    private val VERSUS = Regex("""\S\s+(?:vs?\.?|@|x)\s+\S""", RegexOption.IGNORE_CASE)
    private val TIME = Regex("""\b\d{1,2}[:.h]\d{2}\b|\b\d{1,2}\s?(?:am|pm)\b""", RegexOption.IGNORE_CASE)

    private val DATE = Regex("""\b\d{1,2}[./-]\d{1,2}(?:[./-]\d{2,4})?\b|\b\d{1,2}(?:st|nd|rd|th)?\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)""", RegexOption.IGNORE_CASE)
    private val EVENT_WORD = Regex("""(?<!main )\bevents?\b|\bppv\b""", RegexOption.IGNORE_CASE) // not Sky Sports Main Event

    /** A channel a provider renames for each event (in an event group, or named with a date, a time or "Event"): its number says nothing tomorrow. */
    fun renamedDaily(channelName: String, group: String?): Boolean =
        isEventGroup(group) || TIME.containsMatchIn(channelName) || DATE.containsMatchIn(channelName) || EVENT_WORD.containsMatchIn(channelName)

    fun isEventGroup(group: String?): Boolean = group != null && fold(group).let { g -> GROUPS.any { g.contains(it) } }

    /** True when the channel's name carries an event: a matchup, a start time, or at least two words of its own. */
    fun isEvent(channelName: String): Boolean {
        val f = fold(channelName)
        if (PLACEHOLDERS.any { f.contains(it) }) return false
        if (VERSUS.containsMatchIn(channelName) || TIME.containsMatchIn(channelName)) return true
        return f.trim().split(' ').count { w -> w.length >= 2 && w.any(Char::isLetter) && w !in NOISE } >= 2
    }
}

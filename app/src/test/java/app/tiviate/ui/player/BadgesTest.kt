package app.tiviate.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** Discussion #173: the sound tracks' and subtitles' languages as one short badge. */
class BadgesTest {
    @Test
    fun languagesAreShortAndEachOnce() {
        assertEquals("DE · EN", languagesBadge(listOf("de", "en", "de")))
        assertEquals("RU", languagesBadge(listOf("ru-x-a5c072fa", "ru")))
        assertEquals("ZH · EN", languagesBadge(listOf("zh", null, "en", "und")))
    }

    @Test
    fun withoutLanguagesTheNumberOfTracks() {
        assertEquals("2", languagesBadge(listOf(null, "und")))
    }
}

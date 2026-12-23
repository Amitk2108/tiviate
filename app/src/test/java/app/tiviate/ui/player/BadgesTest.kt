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

    /** GitHub #186: 1216×684 was called 576p beside a Quality of 1216 × 684. */
    @Test
    fun resolutionIsTheNearestUsualName() {
        assertEquals("720p", resolutionLabel(684, 1216))
        assertEquals("720p", resolutionLabel(720))
        assertEquals("576p", resolutionLabel(576, 1024))
        assertEquals("576p", resolutionLabel(540, 960))
        assertEquals("1080p", resolutionLabel(1080))
        assertEquals("1080p", resolutionLabel(800, 1920)) // a wide film letterboxed in Full HD
        assertEquals("4K", resolutionLabel(2160))
        assertEquals("480p", resolutionLabel(480, 640))
    }
}

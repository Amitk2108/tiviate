package app.tiviate.ui.settings

import app.tiviate.data.ai.CATALOGUE
import app.tiviate.data.ai.SettingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings' search: every word must match; names first; the viewer's language and English both work. */
class SettingsSearchTest {
    private val rows = listOf(
        SettingInfo("a", "Subtitle size", "Playback", "More", null),
        SettingInfo("b", "Audio language", "Playback", "For all channels", "Subtitles follow it"),
        SettingInfo("c", "Accent colour", "Appearance", null, null),
    )
    private val german = mapOf("Accent colour" to "Akzentfarbe", "Appearance" to "Darstellung")

    @Test
    fun everyWordMustMatchAndNamesComeFirst() {
        assertEquals(listOf("a", "b"), searchSettings("subtitle", rows) { it }.map { it.id })
        assertEquals(listOf("a"), searchSettings("SUBTITLE  size", rows) { it }.map { it.id })
        assertEquals("the heading counts", listOf("b"), searchSettings("all channels", rows) { it }.map { it.id })
        assertTrue(searchSettings("   ", rows) { it }.isEmpty())
        assertTrue(searchSettings("zzz", rows) { it }.isEmpty())
    }

    @Test
    fun theViewersLanguageAndEnglishBothFindARowAccentsAside() {
        val tr: (String) -> String = { german[it] ?: it }
        assertEquals(listOf("c"), searchSettings("akzent", rows, tr).map { it.id })
        assertEquals(listOf("c"), searchSettings("accent", rows, tr).map { it.id })
        assertEquals(listOf("c"), searchSettings("darstellüng", rows, tr).map { it.id })
    }

    @Test
    fun theRealCatalogueFindsCommonSettings() {
        assertTrue(searchSettings("pin", CATALOGUE) { it }.any { it.id == "setting_pin_set" })
        assertEquals("setting_buffer", searchSettings("buffer size", CATALOGUE) { it }.first().id)
    }
}

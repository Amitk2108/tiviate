package app.tiviate.ui.welcome

import org.junit.Assert.assertEquals
import org.junit.Test

/** The welcome headline puts the app's name on its own line, in the accent colour, only when the sentence ends with it. */
class BrandTitleTest {

    @Test
    fun nameAtTheEndGoesOnItsOwnLine() {
        assertEquals("Welcome to\nTiviate" to 11, brandTitle("Welcome to Tiviate", "Tiviate"))
        assertEquals("Willkommen bei\nTVphile!" to 15, brandTitle("Willkommen bei TVphile!", "TVphile"))
    }

    @Test
    fun nameFirstOrInsideStaysOnOneLine() {
        assertEquals("Tiviate'e hoş geldiniz" to 0, brandTitle("Tiviate'e hoş geldiniz", "Tiviate"))
        assertEquals("Tiviate में आपका स्वागत है" to 0, brandTitle("Tiviate में आपका स्वागत है", "Tiviate"))
    }

    @Test
    fun noNameNoColour() {
        assertEquals("Welcome" to -1, brandTitle("Welcome", "Tiviate"))
    }
}

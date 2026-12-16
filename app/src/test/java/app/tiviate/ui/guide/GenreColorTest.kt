package app.tiviate.ui.guide

import androidx.compose.ui.graphics.Color
import app.tiviate.core.xmltv.XmltvProgramme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Settings → Colour shows by genre: the guide's own categories pick the edge colour. */
class GenreColorTest {
    @Test
    fun noCategoryAndNoEpisodeHasNoColour() = assertNull(genreColor(null, null))

    @Test
    fun anUnknownGenreHasNoColour() = assertNull(genreColor("Talk", null))

    @Test
    fun aFilmIsPurple() = assertEquals(Color(0xFFB06CFF), genreColor("Spielfilm", null))

    @Test
    fun anEpisodeNumberMakesItASeries() = assertEquals(Color(0xFFFF5FA2), genreColor("Drama", "S01E02"))

    @Test
    fun newsWinsOverSeries() = assertEquals(Color(0xFF3B8BFF), genreColor("Series${XmltvProgramme.CATEGORY_SEPARATOR}News", null))
}

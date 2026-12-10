package app.tiviate.core.match

import app.tiviate.core.match.ProgrammeKind.DOCUMENTARIES
import app.tiviate.core.match.ProgrammeKind.KIDS
import app.tiviate.core.match.ProgrammeKind.MOVIES
import app.tiviate.core.match.ProgrammeKind.NEWS
import app.tiviate.core.match.ProgrammeKind.SERIES
import app.tiviate.core.match.ProgrammeKind.SPORTS
import org.junit.Assert.assertEquals
import org.junit.Test

/** Radar's kinds (GitHub #77), from the guide's own categories in several languages. */
class ProgrammeKindsTest {
    private fun kinds(vararg categories: String, episode: Boolean = false) = ProgrammeKinds.of(categories.toList(), episode)

    @Test
    fun categoriesInSeveralLanguagesGiveTheKind() {
        listOf("Movie", "Spielfilm", "Película", "Film", "Cinéma").forEach { assertEquals(it, setOf(MOVIES), kinds(it)) }
        listOf("News", "Nachrichten", "Noticias", "Actualités", "Notizie").forEach { assertEquals(it, setOf(NEWS), kinds(it)) }
        listOf("Children", "Kinder", "Animation", "Cartoons", "Infantil").forEach { assertEquals(it, setOf(KIDS), kinds(it)) }
        listOf("Documentary", "Dokumentation", "Documental", "Doku").forEach { assertEquals(it, setOf(DOCUMENTARIES), kinds(it)) }
        listOf("Series", "Sitcom", "Serie", "Soap").forEach { assertEquals(it, setOf(SERIES), kinds(it)) }
        assertEquals(setOf(SPORTS), kinds("Football"))
    }

    @Test
    fun serieAIsFootballAndAnEpisodeIsASeries() {
        assertEquals(setOf(SPORTS), kinds("Serie A"))
        assertEquals(setOf(SERIES), kinds(episode = true))
        assertEquals("a film is a film, episode number or not", setOf(MOVIES), kinds("Movie", episode = true))
        assertEquals("one programme can be two kinds", setOf(KIDS, MOVIES), kinds("Animation", "Movie"))
        assertEquals(emptySet<ProgrammeKind>(), kinds("Drama"))
    }
}

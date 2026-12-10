package app.tiviate.core.match

import app.tiviate.core.match.SportsDetector.fold

/** What a programme is, for Radar's choices (GitHub #77). */
enum class ProgrammeKind { SPORTS, MOVIES, SERIES, NEWS, KIDS, DOCUMENTARIES }

/** Tells a programme's kinds from the guide's own categories (several languages), offline; an episode number means a series. */
object ProgrammeKinds {
    private val SERIE_A = fold("serie a")
    private val WORDS = mapOf(
        ProgrammeKind.MOVIES to words("movie", "movies", "film", "films", "spielfilm", "pelicula", "peliculas", "cinema", "cine", "kino", "filme", "filmes"),
        ProgrammeKind.SERIES to words("series", "serie", "serien", "sitcom", "soap", "telenovela"),
        ProgrammeKind.NEWS to words("news", "nachrichten", "noticias", "noticiero", "actualites", "actualite", "notizie", "nieuws", "telegiornale", "новости"),
        ProgrammeKind.KIDS to words("kids", "children", "childrens", "kinder", "animation", "animated", "cartoon", "cartoons", "infantil", "enfants", "jeunesse", "bambini"),
        ProgrammeKind.DOCUMENTARIES to words("documentary", "documentaries", "dokumentation", "dokumentarfilm", "doku", "documental", "documentaire", "documentario"),
    )

    fun of(categories: List<String>, hasEpisode: Boolean): Set<ProgrammeKind> {
        val folded = categories.map { fold(it).replace(SERIE_A, " ") }
        val kinds = WORDS.filter { (_, words) -> folded.any { c -> words.any(c::contains) } }.keys.toMutableSet()
        if (SportsDetector.isSportCategory(categories)) kinds += ProgrammeKind.SPORTS
        if (hasEpisode && ProgrammeKind.MOVIES !in kinds && ProgrammeKind.SPORTS !in kinds) kinds += ProgrammeKind.SERIES
        return kinds
    }

    private fun words(vararg list: String) = list.map(::fold)
}

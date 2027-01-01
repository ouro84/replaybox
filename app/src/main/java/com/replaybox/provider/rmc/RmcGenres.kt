package com.replaybox.provider.rmc

import com.replaybox.core.model.Genre
import com.replaybox.core.model.Titles

/**
 * RMC+'s `nature` and `genre` on the canonical Genres (SPEC « Provider RMC+ », pairs seen on
 * 2026-12-31). The nature decides, except for fiction. Unknown: no Genre, never a guess.
 */
object RmcGenres {

    private val natures: Map<String, Genre> = mapOf(
        "documentaires" to Genre.DOCUMENTARY,
        "documentaire" to Genre.DOCUMENTARY,
        "divertissement" to Genre.ENTERTAINMENT,
        "info" to Genre.SPORT_AND_INFO,
        "sport" to Genre.SPORT_AND_INFO,
        "emission" to Genre.SPORT_AND_INFO,
        "magazine" to Genre.SPORT_AND_INFO,
    )

    /** For fiction, and for a tile without a nature. */
    private val genres: Map<String, Genre> = mapOf(
        "cinema" to Genre.MOVIES,
        "telefilms" to Genre.MOVIES,
        "series" to Genre.SERIES,
        "telenovelas" to Genre.SERIES,
        "documentaires" to Genre.DOCUMENTARY,
        "documentaire" to Genre.DOCUMENTARY,
        "reportages" to Genre.DOCUMENTARY,
        "economie" to Genre.SPORT_AND_INFO,
    )

    fun map(nature: String?, genre: String?): Set<Genre> {
        val kind = nature?.let(Titles::normalize)
        val found = natures[kind] ?: genres[genre?.let(Titles::normalize)].takeIf { kind == null || kind == FICTION }
        return setOfNotNull(found)
    }

    private const val FICTION = "fiction"
}

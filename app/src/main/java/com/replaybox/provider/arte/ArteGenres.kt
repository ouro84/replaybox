package com.replaybox.provider.arte

import com.replaybox.core.model.Genre

/** A slice of the catalogue zone read at every refresh: its first [pages] pages, newest first. */
data class ArteCategory(val code: String, val subcategory: String?, val pages: Int, val genre: Genre)

/** Arte's taxonomy on the canonical Genres (SPEC « Provider Arte », decisions of 2026-12-22). */
object ArteGenres {

    /** `genre.id` of the concerts, operas and shows. */
    const val CONCERT = 5

    /**
     * What a refresh reads: 30 pages of 20, the whole of it (no Index: a complete crawl would take
     * about 590 requests). Jeunesse is a sub-category of ACT and comes first: it wins over it.
     */
    val LISTING: List<ArteCategory> = listOf(
        ArteCategory("ACT", "JUN", 1, Genre.YOUTH),
        ArteCategory("CIN", null, 5, Genre.MOVIES),
        ArteCategory("SER", null, 5, Genre.SERIES),
        ArteCategory("ARS", null, 5, Genre.CONCERTS_AND_SHOWS),
        ArteCategory("SCI", null, 3, Genre.DOCUMENTARY),
        ArteCategory("HIS", null, 3, Genre.DOCUMENTARY),
        ArteCategory("DEC", null, 4, Genre.DOCUMENTARY),
        ArteCategory("CPO", null, 2, Genre.DOCUMENTARY),
        ArteCategory("ACT", null, 2, Genre.SPORT_AND_INFO),
    )

    /**
     * A search result names no category, only its `genre.id`. 4 (« Émissions ») is mostly listed
     * under Documentaire (72 of 100 items on 2026-12-22). Unknown or missing: no Genre, never a guess.
     */
    fun ofSearch(genreId: Int?): Set<Genre> = when (genreId) {
        1, 4 -> setOf(Genre.DOCUMENTARY)
        2 -> setOf(Genre.MOVIES)
        3 -> setOf(Genre.SERIES)
        CONCERT -> setOf(Genre.CONCERTS_AND_SHOWS)
        else -> emptySet()
    }
}

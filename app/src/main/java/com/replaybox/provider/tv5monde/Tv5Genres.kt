package com.replaybox.provider.tv5monde

import com.replaybox.core.model.Genre

/**
 * TV5MONDE+ categories to Genres (SPEC « Provider TV5MONDE+ »): every `category_new` seen on the 1252
 * titles of 2027-01-01. `subcategory_new` says what a film, a series or an evening's entertainment is
 * made of. An unknown category gives no Genre.
 */
object Tv5Genres {

    private val categories: Map<String, Genre> = mapOf(
        "films" to Genre.MOVIES,
        "series" to Genre.SERIES,
        "documentaires" to Genre.DOCUMENTARY,
        // Cookery, travel, portraits of artists: what Arte files under Découverte and Culture pop.
        "culture-et-art-de-vivre" to Genre.DOCUMENTARY,
        "info-et-societe" to Genre.SPORT_AND_INFO,
        "sport" to Genre.SPORT_AND_INFO,
        "jeunesse" to Genre.YOUTH,
        "divertissement" to Genre.ENTERTAINMENT,
    )

    private val fiction: Map<String, Set<Genre>> = mapOf(
        "policier-et-suspense" to setOf(Genre.CRIME_THRILLER),
        "comedie" to setOf(Genre.COMEDY),
        "drame" to setOf(Genre.DRAMA),
        "comedie-dramatique" to setOf(Genre.COMEDY, Genre.DRAMA),
        // A documentary shown in cinemas is filed under the films.
        "documentaires" to setOf(Genre.DOCUMENTARY),
    )

    private val onStage = setOf("musique", "spectacles")

    fun map(categories: Collection<String>, subcategories: Collection<String>): Set<Genre> {
        val genres = categories.mapNotNullTo(linkedSetOf()) { this.categories[it] }
        if (Genre.MOVIES in genres || Genre.SERIES in genres) subcategories.forEach { genres += fiction[it].orEmpty() }
        if (Genre.ENTERTAINMENT in genres && subcategories.any { it in onStage }) {
            genres -= Genre.ENTERTAINMENT
            genres += Genre.CONCERTS_AND_SHOWS
        }
        return genres
    }
}

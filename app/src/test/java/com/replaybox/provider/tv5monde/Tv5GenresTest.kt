package com.replaybox.provider.tv5monde

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Genre
import org.junit.Test

class Tv5GenresTest {

    private fun of(category: String, vararg subcategories: String) = Tv5Genres.map(listOf(category), subcategories.toList())

    @Test
    fun `the eight categories measured`() {
        assertThat(of("films")).containsExactly(Genre.MOVIES)
        assertThat(of("series")).containsExactly(Genre.SERIES)
        assertThat(of("documentaires")).containsExactly(Genre.DOCUMENTARY)
        assertThat(of("culture-et-art-de-vivre")).containsExactly(Genre.DOCUMENTARY)
        assertThat(of("info-et-societe")).containsExactly(Genre.SPORT_AND_INFO)
        assertThat(of("sport")).containsExactly(Genre.SPORT_AND_INFO)
        assertThat(of("jeunesse")).containsExactly(Genre.YOUTH)
        assertThat(of("divertissement")).containsExactly(Genre.ENTERTAINMENT)
    }

    @Test
    fun `a film or a series says what it is made of`() {
        assertThat(of("films", "policier-et-suspense")).containsExactly(Genre.MOVIES, Genre.CRIME_THRILLER)
        assertThat(of("series", "comedie-dramatique")).containsExactly(Genre.SERIES, Genre.COMEDY, Genre.DRAMA)
        assertThat(of("films", "documentaires")).containsExactly(Genre.MOVIES, Genre.DOCUMENTARY)
        assertThat(of("films", "court-metrage")).containsExactly(Genre.MOVIES)
        // The same word elsewhere is no fiction.
        assertThat(of("info-et-societe", "drame")).containsExactly(Genre.SPORT_AND_INFO)
    }

    @Test
    fun `music and shows leave Divertissement`() {
        assertThat(of("divertissement", "musique")).containsExactly(Genre.CONCERTS_AND_SHOWS)
        assertThat(of("divertissement", "spectacles")).containsExactly(Genre.CONCERTS_AND_SHOWS)
        assertThat(of("divertissement", "jeux")).containsExactly(Genre.ENTERTAINMENT)
    }

    @Test
    fun `an unknown category gives no Genre`() {
        assertThat(of("nouvelle-categorie", "comedie")).isEmpty()
        assertThat(Tv5Genres.map(emptyList(), emptyList())).isEmpty()
    }
}

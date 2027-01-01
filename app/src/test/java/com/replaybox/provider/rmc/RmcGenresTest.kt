package com.replaybox.provider.rmc

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Genre
import org.junit.Test

/** The pairs seen on the 14 pages of 2026-12-31. */
class RmcGenresTest {

    private fun map(nature: String?, vararg genres: String?) = genres.map { RmcGenres.map(nature, it) }.distinct()

    @Test
    fun `fiction goes by its genre`() {
        assertThat(map("Fiction", "Cinema", "Téléfilms")).containsExactly(setOf(Genre.MOVIES))
        assertThat(map("Fiction", "Séries", "Télénovelas")).containsExactly(setOf(Genre.SERIES))
        assertThat(map("Fiction", "Documentaires", "Documentaire")).containsExactly(setOf(Genre.DOCUMENTARY))
    }

    @Test
    fun `the rest goes by its nature`() {
        assertThat(map("Documentaires", "Société", "Crimes", "Sport", "Science-fiction", null)).containsExactly(setOf(Genre.DOCUMENTARY))
        assertThat(map("Documentaire", "Sport")).containsExactly(setOf(Genre.DOCUMENTARY))
        assertThat(map("Divertissement", "People", "Humour", "Sport")).containsExactly(setOf(Genre.ENTERTAINMENT))
        assertThat(map("Info", "Grands reportages", "Actu", "Talk Show", "politique")).containsExactly(setOf(Genre.SPORT_AND_INFO))
        assertThat(map("Sport", "MMA", "Talk Show", null)).containsExactly(setOf(Genre.SPORT_AND_INFO))
        assertThat(map("Emission", "Economie", "Info") + map("Magazine", "Economie")).containsExactly(setOf(Genre.SPORT_AND_INFO), setOf(Genre.SPORT_AND_INFO))
    }

    @Test
    fun `without a nature the genre alone decides, and the unknown stays without a Genre`() {
        assertThat(map(null, "Reportages")).containsExactly(setOf(Genre.DOCUMENTARY))
        assertThat(map(null, "Economie")).containsExactly(setOf(Genre.SPORT_AND_INFO))
        assertThat(map("Fiction", "Inconnu", null) + map("Inconnu", "Inconnu")).containsExactly(emptySet<Genre>(), emptySet<Genre>())
    }
}

package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.ShowId
import org.junit.Test

class EpisodeLabelsTest {

    @Test
    fun `numbering is prefixed when both numbers are known`() {
        assertThat(EpisodeLabels.shortNumbering(2, 4, "Le Dernier Mot")).isEqualTo(2 to 4)
    }

    @Test
    fun `no numbering without both numbers`() {
        assertThat(EpisodeLabels.shortNumbering(null, 4, "Le Dernier Mot")).isNull()
        assertThat(EpisodeLabels.shortNumbering(2, null, "Le Dernier Mot")).isNull()
    }

    @Test
    fun `a title that already carries the numbering is left alone`() {
        // TF1 « HPI - S05 E08 - Supernova », France TV « S1 E7 - À ciel ouvert ».
        assertThat(EpisodeLabels.shortNumbering(5, 8, "HPI - S05 E08 - Supernova")).isNull()
        assertThat(EpisodeLabels.shortNumbering(1, 7, "S1 E7 - À ciel ouvert")).isNull()
        assertThat(EpisodeLabels.shortNumbering(1, 17, "S1 E7 - À ciel ouvert")).isEqualTo(1 to 17)
    }

    @Test
    fun `season 0 or episode 0 is not a numbering`() {
        assertThat(EpisodeLabels.shortNumbering(0, 0, "Super Mario Bros. le film")).isNull()
        assertThat(EpisodeLabels.shortNumbering(0, 3, "Un titre")).isNull()
        assertThat(EpisodeLabels.shortNumbering(2, 0, "Un titre")).isNull()
        assertThat(EpisodeLabels.real(0)).isNull()
        assertThat(EpisodeLabels.real(1)).isEqualTo(1)
    }

    @Test
    fun `a menu never says Saison 0`() {
        fun season(number: Int?, title: String) = Season(SeasonId("s"), ShowId("p"), number, title)
        assertThat(seasonName(season(4, "Saison 4"), "Marleau")).isEqualTo("Saison 4")
        assertThat(seasonName(season(null, "Divers"), "Marleau")).isEqualTo("Divers")
        assertThat(seasonName(season(0, "Saison 0"), "Noël à la maison")).isEqualTo("Noël à la maison")
    }
}

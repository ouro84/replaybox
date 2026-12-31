package com.replaybox.provider.francetv

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveAntenna
import org.junit.Test
import java.text.Collator
import java.util.Locale

class FtvRegionsTest {

    @Test
    fun `the 24 regions of France 3 and NoA, each with its own Flux`() {
        assertThat(FtvRegions.FRANCE_3).hasSize(25)
        assertThat(FtvRegions.FRANCE_3.map { it.id }.distinct()).hasSize(25)
        assertThat(FtvRegions.FRANCE_3.map { it.siId }.distinct()).hasSize(25)
        val pages = listOf(
            "france-3_auvergne-rhone-alpes", "france-3_bourgogne-franche-comte", "france-3_bretagne", "france-3_centre-val-de-loire",
            "france-3_corse-viastella", "france-3_grand-est", "france-3_hauts-de-france", "france-3_normandie", "france-3_nouvelle-aquitaine",
            "france-3_occitanie", "france-3_paris-ile-de-france", "france-3_pays-de-la-loire", "france-3_provence-alpes-cote-d-azur",
        )
        assertThat(FtvRegions.FRANCE_3.map { it.page }.toSet()).containsExactlyElementsIn(pages)
        assertThat(FtvRegions.PAGES).containsAtLeastElementsIn(pages)
        assertThat(pages.map { FtvRegions.PAGE_NAMES[it] }.distinct()).containsExactly("France 3")
    }

    @Test
    fun `they read in French alphabetical order of their short name`() {
        val names = FtvRegions.FRANCE_3.map { it.label.name }

        assertThat(names).isEqualTo(names.sortedWith(Collator.getInstance(Locale.FRENCH)))
        assertThat(names).containsAtLeast("Alpes", "Côte d'Azur", "NoA", "Rhône-Alpes").inOrder()
    }

    @Test
    fun `a name in full, and the short one of the card`() {
        val byId = FtvRegions.FRANCE_3.associateBy { it.id.value }

        assertThat(byId.getValue("france-3-bretagne").name).isEqualTo("France 3 Bretagne")
        assertThat(byId.getValue("france-3-bretagne").label).isEqualTo(LiveAntenna("France 3", "Bretagne"))
        assertThat(byId.getValue("noa").name).isEqualTo("NoA")
        assertThat(byId.getValue("noa").label).isEqualTo(LiveAntenna("France 3", "NoA"))
    }

    @Test
    fun `Home's Genre rails keep the national Chaînes only`() {
        assertThat(FtvRegions.withoutLocal(listOf("tf1", "france-3", "france-3_bretagne", "arte"))).containsExactly("tf1", "france-3", "arte").inOrder()
    }
}

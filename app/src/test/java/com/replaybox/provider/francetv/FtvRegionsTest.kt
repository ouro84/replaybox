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
        assertThat(FtvRegions.FRANCE_3.map { it.page }.distinct()).hasSize(13)
        assertThat(FtvRegions.PAGES).containsAtLeastElementsIn(FtvRegions.FRANCE_3.map { it.page })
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

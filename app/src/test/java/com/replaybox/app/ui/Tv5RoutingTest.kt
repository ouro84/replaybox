package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.R
import com.replaybox.core.data.FakeProvider
import com.replaybox.core.model.Channel
import org.junit.Test

class Tv5RoutingTest {

    @Test
    fun `tv5 ids go to TV5MONDE+, the others where they went`() {
        for (id in listOf("tv5:107571104_74079A", "tv5:107571104_74079A:1", "tv5:107527474_74079A:")) {
            assertThat(groupOfId(id)).isEqualTo(ProviderGroups.TV5MONDE)
        }
        assertThat(groupOfId("107571104_74079A")).isEqualTo(ProviderGroups.TF1)
        assertThat(groupOfId("arte:098037-001-A")).isEqualTo(ProviderGroups.ARTE)
    }

    @Test
    fun `its chip has its own name`() {
        assertThat(filterLabel(ProviderGroups.TV5MONDE)).isEqualTo(R.string.filter_tv5monde)
        assertThat(filterLabel(ProviderGroups.M6)).isEqualTo(R.string.filter_m6)
    }

    @Test
    fun `its replay keeps the language alone, its captions their place`() {
        assertThat(rolesCount("tv5:107571104_74079A")).isFalse()
        assertThat(captionInset("tv5mondeplus")).isEqualTo(0f)
    }

    @Test
    fun `a result of a Chaîne that asks its server is listed before its page opens`() {
        val providers = listOf(
            FakeProvider(channel = Channel("tf1", "TF1")),
            FakeProvider(channel = Channel("arte", "Arte"), listsRecentOnly = true, searchesRemotely = true),
            FakeProvider(channel = Channel("tv5mondeplus", "TV5MONDE+"), searchesRemotely = true),
        )

        assertThat(SearchFusion.toRemember("tv5mondeplus", providers)).isEqualTo("tv5mondeplus")
        assertThat(SearchFusion.toRemember("arte", providers)).isEqualTo("arte")
        assertThat(SearchFusion.toRemember("tf1", providers)).isNull()
        assertThat(SearchFusion.toRemember(null, providers)).isNull()
    }
}

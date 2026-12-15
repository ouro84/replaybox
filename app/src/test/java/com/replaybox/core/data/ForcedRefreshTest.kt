package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Channel
import com.replaybox.provider.api.CachedProvider
import org.junit.Test

/** ADR 0002 startup refresh: forced, even while the cached listing is fresh. */
class ForcedRefreshTest {

    @Test
    fun `refreshListings reaches the network behind a cache-first Provider`() {
        blocking {
            val dao = FakeCatalogDao()
            val catalog = CatalogStore(dao) { 1_000L }
            val network = FakeProvider(channel = Channel("tf1", "TF1+"), showsResult = listOf(show("new", "Nouveau")))
            dao.putListing("tf1", listOf(show("old", "Ancien")), 900L) // fresh: well within the TTL

            catalog.refreshListings(listOf(CachedProvider(network, catalog)))

            assertThat(network.showsCalls).isEqualTo(1)
            assertThat(dao.shows("tf1").map { it.id.value }).containsExactly("new")
        }
    }

    @Test
    fun `refreshListings reports how many Chaînes failed`() {
        blocking {
            val dao = FakeCatalogDao()
            val catalog = CatalogStore(dao) { 1_000L }
            val down = java.io.IOException("offline")
            val allDown = catalog.refreshListings(
                listOf(
                    FakeProvider(channel = Channel("tf1", "TF1+"), showsError = down),
                    FakeProvider(channel = Channel("ftv", "France TV"), showsError = down),
                ),
            )
            assertThat(allDown).isEqualTo(2)

            val oneDown = catalog.refreshListings(
                listOf(
                    FakeProvider(channel = Channel("tf1", "TF1+"), showsResult = listOf(show("t", "Tracker"))),
                    FakeProvider(channel = Channel("ftv", "France TV"), showsError = down),
                ),
            )
            assertThat(oneDown).isEqualTo(1)
            assertThat(dao.shows("tf1").map { it.id.value }).containsExactly("t")
        }
    }

    @Test
    fun `refreshListings remembers which Chaînes failed their latest refresh`() {
        blocking {
            val catalog = CatalogStore(FakeCatalogDao()) { 1_000L }
            val down = java.io.IOException("offline")
            assertThat(catalog.unreachableChannels()).isEmpty()

            catalog.refreshListings(
                listOf(
                    FakeProvider(channel = Channel("tf1", "TF1+"), showsError = down),
                    FakeProvider(channel = Channel("ftv", "France TV"), showsError = down),
                ),
            )
            assertThat(catalog.unreachableChannels()).containsExactly("tf1", "ftv")

            catalog.refreshListings(
                listOf(FakeProvider(channel = Channel("tf1", "TF1+"), showsResult = listOf(show("t", "Tracker")))),
            )
            assertThat(catalog.unreachableChannels()).containsExactly("ftv")
        }
    }

    @Test
    fun `a failed refresh re-ticks the readers so Home can show the stale notice`() {
        blocking {
            val catalog = CatalogStore(FakeCatalogDao()) { 1_000L }
            val before = catalog.updates.value

            catalog.refreshListings(
                listOf(FakeProvider(channel = Channel("tf1", "TF1+"), showsError = java.io.IOException("offline"))),
            )

            assertThat(catalog.updates.value).isGreaterThan(before)
        }
    }
}

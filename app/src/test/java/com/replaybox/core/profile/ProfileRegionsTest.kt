package com.replaybox.core.profile

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.ProfileRegionEntity
import com.replaybox.core.data.blocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Test

/** « Ma région » and « Mon territoire » belong to a Profile, and follow a switch and a Sync. */
class ProfileRegionsTest {

    private val anna = Profile("anna", "Anna", 0)
    private val zoe = Profile("zoe", "Zoé", 1)
    private val current = MutableStateFlow(anna)
    private val dao = FakeProfileDao()
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private var now = 1_000L

    @After
    fun stop() = scope.cancel()

    private fun regions(ready: suspend () -> Unit = {}) = ProfileRegions(dao, current, scope, clock = { now }, ready = ready)

    private fun stored(profileId: String, region: String?) {
        dao.regionRows[profileId] = ProfileRegionEntity(profileId, region, null, 1, 0)
    }

    @Test
    fun `a Profile that never chose has none`() {
        assertThat(regions().choice.value).isEqualTo(RegionChoice(null, null))
        assertThat(dao.regionRows).isEmpty()
    }

    @Test
    fun `each Profile has its own, and a switch shows the other's`() {
        stored("anna", "france-3-bretagne")
        val regions = regions()
        assertThat(regions.choice.value.region).isEqualTo("france-3-bretagne")

        current.value = zoe
        assertThat(regions.choice.value.region).isNull()
        now = 2_000
        regions.update { it.copy(region = "noa", territory = "la1ere-mayotte") }

        assertThat(regions.choice.value).isEqualTo(RegionChoice("noa", "la1ere-mayotte"))
        assertThat(dao.regionRows["zoe"]).isEqualTo(ProfileRegionEntity("zoe", "noa", "la1ere-mayotte", 2_000, 2_000))
        assertThat(dao.regionRows["anna"]?.region).isEqualTo("france-3-bretagne")
    }

    @Test
    fun `no region is a choice too, with its date`() {
        stored("anna", "france-3-bretagne")
        now = 3_000

        regions().update { it.copy(region = null) }

        assertThat(dao.regionRows["anna"]).isEqualTo(ProfileRegionEntity("anna", null, null, 3_000, 0))
    }

    @Test
    fun `a new territory leaves the date of the region alone`() {
        stored("anna", "france-3-bretagne")
        now = 3_000

        regions().update { it.copy(territory = "la1ere-mayotte") }

        assertThat(dao.regionRows["anna"]).isEqualTo(ProfileRegionEntity("anna", "france-3-bretagne", "la1ere-mayotte", 1, 3_000))
    }

    @Test
    fun `a region that a Sync wrote shows at once and is not written back`() {
        val regions = regions()
        stored("anna", "france-3-alsace")

        blocking { regions.reload() }

        assertThat(regions.choice.value.region).isEqualTo("france-3-alsace")
        assertThat(dao.regionRows["anna"]?.regionAt).isEqualTo(1)
    }

    @Test
    fun `an unreadable row is never overwritten`() {
        stored("anna", "france-3-bretagne")
        dao.beforeRegionRead = { error("disk") }
        val regions = regions()

        regions.update { it.copy(region = "noa") }

        assertThat(dao.regionRows["anna"]?.region).isEqualTo("france-3-bretagne")
    }

    @Test
    fun `whoever waits for the choice gets the current Profile's, during a switch too`() {
        stored("anna", "france-3-bretagne")
        stored("zoe", "noa")
        val start = CompletableDeferred<Unit>()
        val regions = regions(ready = { start.await() })
        suspend fun read(): String? {
            regions.awaitLoaded()
            return regions.choice.value.region
        }
        val first = scope.async { read() }
        assertThat(first.isCompleted).isFalse()
        start.complete(Unit)
        assertThat(blocking { first.await() }).isEqualTo("france-3-bretagne")

        val zoeRead = CompletableDeferred<Unit>()
        dao.beforeRegionRead = { zoeRead.await() }
        current.value = zoe
        val second = scope.async { read() }
        assertThat(second.isCompleted).isFalse()
        zoeRead.complete(Unit)
        assertThat(blocking { second.await() }).isEqualTo("noa")
    }
}

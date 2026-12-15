package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.CatalogStore
import org.junit.Test

/**
 * Issue #79: the startup refresh runs once per process, and the box keeps the process for days.
 * Back on Home (from the background or a Programme), the Chaînes past the TTL refresh again.
 */
class ForegroundRefreshTest {

    private val now = 10 * CatalogStore.TTL_MS

    @Test
    fun onlyListingsPastTheTtlOrNeverListedAreRefreshed() {
        val listings = linkedMapOf(
            "tf1" to now - CatalogStore.TTL_MS - 1,
            "france-2" to now - 60_000L,
            "m6" to null,
            "tmc" to now - CatalogStore.TTL_MS,
        )

        assertThat(staleChannels(listings, now)).containsExactly("tf1", "m6").inOrder()
    }

    @Test
    fun freshListingsNeedNothing() {
        assertThat(staleChannels(mapOf("tf1" to now, "france-2" to now - 1), now)).isEmpty()
    }

    @Test
    fun theCheckWaitsUntilTheStartupRefreshIsDone() {
        assertThat(shouldRecheck(startupDone = false, lastCheck = null, elapsed = 0L)).isFalse()
        assertThat(shouldRecheck(startupDone = true, lastCheck = null, elapsed = 0L)).isTrue()
    }

    @Test
    fun theCheckRunsAtMostEveryTenMinutes() {
        val last = 1_000_000L

        assertThat(shouldRecheck(true, last, last + RECHECK_INTERVAL_MS - 1)).isFalse()
        assertThat(shouldRecheck(true, last, last + RECHECK_INTERVAL_MS)).isTrue()
    }
}

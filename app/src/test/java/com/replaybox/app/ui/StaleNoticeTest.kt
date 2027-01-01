package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.CatalogStore
import org.junit.Test

/**
 * ADR 0002: a Chaîne is marked « Catalogue du [date] · X injoignable » when its refresh failed,
 * not merely because its cache is old. Issue #77: the notice used to claim every source
 * unreachable for the first ~30 s of a cold start, while the refresh was still running.
 */
class StaleNoticeTest {

    private val now = 10 * CatalogStore.TTL_MS
    private val old = now - CatalogStore.TTL_MS - 1
    private val recent = now - 60_000L

    @Test
    fun anOldCacheNotYetRefreshedIsNotCalledUnreachable() {
        val listings = mapOf("tf1" to old, "france-2" to old, "m6" to old)

        assertThat(staleNotice(listings, unreachable = emptySet(), now = now)).isNull()
    }

    @Test
    fun aFailedRefreshOfAnOldCacheNamesItsSource() {
        val listings = mapOf("tf1" to old, "tmc" to old - 5, "france-2" to old)

        val notice = staleNotice(listings, unreachable = setOf("tf1", "tmc"), now = now)

        assertThat(notice).isEqualTo(StaleNotice(asOf = old - 5, sources = "TF1", sourceCount = 1))
    }

    @Test
    fun severalFailedSourcesAreJoined() {
        val listings = mapOf("tf1" to old, "france-2" to old, "m6" to old)

        val notice = staleNotice(listings, unreachable = setOf("tf1", "france-2", "m6"), now = now)

        assertThat(notice).isEqualTo(StaleNotice(asOf = old, sources = "TF1 et France TV et M6+", sourceCount = 3))
    }

    @Test
    fun arteIsNamed() {
        val notice = staleNotice(mapOf("france-2" to recent, "arte" to old), unreachable = setOf("arte"), now = now)

        assertThat(notice).isEqualTo(StaleNotice(asOf = old, sources = "Arte", sourceCount = 1))
    }

    @Test
    fun tv5mondePlusIsNamed() {
        val notice = staleNotice(mapOf("arte" to old, "tv5mondeplus" to old), unreachable = setOf("arte", "tv5mondeplus"), now = now)

        assertThat(notice).isEqualTo(StaleNotice(asOf = old, sources = "Arte et TV5MONDE+", sourceCount = 2))
    }

    @Test
    fun rmcPlusIsNamed() {
        val notice = staleNotice(mapOf("france-2" to recent, "rmcplus" to old), unreachable = setOf("rmcplus"), now = now)

        assertThat(notice).isEqualTo(StaleNotice(asOf = old, sources = "RMC+", sourceCount = 1))
    }

    @Test
    fun aFailedRefreshOfARecentCacheShowsNothing() {
        val listings = mapOf("tf1" to recent)

        assertThat(staleNotice(listings, unreachable = setOf("tf1"), now = now)).isNull()
    }

    @Test
    fun aChaîneNeverListedShowsNothing() {
        assertThat(staleNotice(mapOf("tf1" to null), unreachable = setOf("tf1"), now = now)).isNull()
    }
}

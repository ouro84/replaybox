package com.replaybox.provider.arte

import com.google.common.truth.Truth.assertThat
import com.replaybox.provider.api.RefreshPausedException
import org.junit.Assert.assertThrows
import org.junit.Test

/** The ceiling when the box's clock is wrong: set back, right again, or not set yet. */
class ArteBudgetTest {
    private val store = InMemoryArteLedgerStore()
    private val hour = 3_600_000L
    private var now = ARTE_NOW.toEpochMilli() + 48 * hour

    /** A new process each time. */
    private fun budget() = ArteBudget(store) { now }

    private fun spendAll() = repeat(ArteBudget.MAX_REQUESTS) { budget().spend() }

    private fun assertPaused(ask: (ArteBudget) -> Unit) {
        assertThrows(RefreshPausedException::class.java) { ask(budget()) }
    }

    @Test
    fun `a clock set back, then right again, opens no new window`() {
        spendAll()
        now -= 13 * hour
        assertPaused { it.spend() }
        now += 13 * hour
        assertPaused { it.spend() }
        now += 12 * hour
        budget().spend()
    }

    @Test
    fun `dates of a clock that ran ahead count twelve hours, not until that day comes`() {
        val right = now
        now += 365 * 24 * hour
        spendAll()
        budget().refused()
        now = right
        assertPaused { it.spend() }
        now += 12 * hour - 1
        assertPaused { it.spend() }
        now += 1
        budget().spend()
    }

    @Test
    fun `refusals and failures keep their wait through a clock set back`() {
        budget().refused()
        budget().listingTried(ok = false)
        budget().programmeTried("arte:RC-1", ok = false)
        now -= 13 * hour
        assertPaused { it.checkListing() }
        now += 13 * hour + 2 * hour
        assertPaused { it.checkListing() }
        now += 10 * hour
        budget().checkListing()
        budget().checkProgramme("arte:RC-1")
    }

    @Test
    fun `a failure dated ahead waits one hour, not until that day comes`() {
        val right = now
        now += 100 * hour
        budget().listingTried(ok = false)
        budget().programmeTried("arte:RC-1", ok = false)
        now = right
        assertPaused { it.checkListing() }
        assertPaused { it.checkProgramme("arte:RC-1") }
        now += hour
        budget().checkListing()
        budget().checkProgramme("arte:RC-1")
    }

    @Test
    fun `a clock not set yet sends nothing and leaves the ledger alone`() {
        budget().spend()
        budget().listingTried(ok = false)
        val before = store.load()
        now = 0
        assertPaused { it.spend() }
        assertPaused { it.checkListing() }
        assertPaused { it.checkProgramme("arte:RC-1") }
        budget().refused()
        budget().listingTried(ok = true)
        assertThat(store.load()).isEqualTo(before)
    }
}

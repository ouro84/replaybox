package com.replaybox.core.data

import com.replaybox.core.health.CiHealthSource
import com.replaybox.core.health.CiLiveHealth
import com.replaybox.core.health.LiveVisibility
import com.replaybox.core.health.LocalHealthStore
import com.replaybox.core.model.LiveChannelId

/** Leaves the Chaînes that last night's check found down out of a [LiveCatalog] (SPEC « Direct »). */
class LiveOutages(
    private val ci: CiHealthSource,
    private val health: LocalHealthStore,
    /** The clock that dates [health]'s successes: they are compared with the check's dates. */
    private val clock: () -> Long,
) {
    /** From the last status kept on the device: no network, but the disk. For the first list shown. */
    fun stored(): Set<LiveChannelId> = hidden(ci.storedLive())

    /** From the status of the day. Without an answer, the last one stands until it is 48 h old. */
    suspend fun refresh(catalog: LiveCatalog) {
        val live = ci.live()
        catalog.hide { hidden(live) }
    }

    private fun hidden(live: List<CiLiveHealth>): Set<LiveChannelId> =
        LiveVisibility.hiddenChannels(live, { health.readLive(it).lastSuccessAt }, clock())
}

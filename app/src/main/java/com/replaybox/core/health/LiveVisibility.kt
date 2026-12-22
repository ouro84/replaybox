package com.replaybox.core.health

import com.replaybox.core.model.LiveChannelId

/** Which Chaînes in Direct are down, and so left out of the list and of zapping (SPEC « Santé du Direct »). */
object LiveVisibility {

    /**
     * Last night's probe failed, and no Flux of the Chaîne was resolved on this device since. A result
     * that is 48 h old, undated, or ahead of [now] (the clocks disagree: its age is unknown) hides nothing.
     *
     * Nor does a KO of the listing: the app reads the same one and drops a missing Chaîne by itself,
     * and what a US runner is shown may differ (geolocked Chaînes).
     */
    fun hidden(ci: CiHealth?, lastLocalSuccess: Long?, now: Long): Boolean {
        if (ci?.state != HealthState.KO || ci.step == LISTING_STEP) return false
        val checkedAt = ci.checkedAt ?: return false
        if (now - checkedAt !in 0 until CiHealthParser.MAX_AGE_MS) return false
        return lastLocalSuccess == null || lastLocalSuccess < checkedAt
    }

    /** The probe's step named after `LiveSource.liveChannels`. */
    private const val LISTING_STEP = "liveChannels"

    /**
     * The Chaînes to hide. A source whose Chaînes all failed the same night hides none: they share one
     * API, so the likely causes are the probe's own (runner blocked, answer changed for it alone).
     * Hiding them would empty the Direct, and a hidden Chaîne cannot be played to prove it wrong.
     */
    fun hiddenChannels(
        live: List<CiLiveHealth>,
        lastLocalSuccess: (LiveChannelId) -> Long?,
        now: Long,
    ): Set<LiveChannelId> = live.groupBy { it.group }.values
        .filter { source -> source.any { it.health.state == HealthState.OK } }
        .flatten()
        .filter { hidden(it.health, lastLocalSuccess(it.channel), now) }
        .map { it.channel }
        .toSet()
}

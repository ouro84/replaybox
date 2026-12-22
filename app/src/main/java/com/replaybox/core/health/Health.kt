package com.replaybox.core.health

import com.replaybox.core.model.LiveChannelId

/** Santé of a Provider (glossary): last night's CI check combined with what this box observed. */
enum class HealthState { OK, KO, UNKNOWN }

/** One Provider's line of `healthcheck.json` (SPEC §Health-check). [checkedAt] in epoch ms. */
data class CiHealth(
    val state: HealthState,
    val step: String?,
    val error: String?,
    val checkedAt: Long?,
)

/** One Chaîne's line of the `live` array of `healthcheck.json`; [group] is the source that carries it. */
data class CiLiveHealth(val channel: LiveChannelId, val group: String, val health: CiHealth)

/** One observed outcome on the box; [error] is a short text (class name + message, ≤ 120 chars). */
data class Outcome(val ok: Boolean, val at: Long, val error: String?)

/** What this box saw of a Provider: last catalogue refresh and last Flux resolution. */
data class LocalHealth(val catalogue: Outcome?, val stream: Outcome?)

/**
 * What this box saw of one Chaîne in Direct: its latest Flux resolution, and when one last worked
 * (kept through later failures). Not part of [LocalHealth]: the Provider badge ignores the Direct.
 */
data class LiveHealth(val latest: Outcome?, val lastSuccessAt: Long?)

object Health {

    /**
     * The worse of the two sides (ROADMAP §M3, Arnaud 2026-11-07): KO > UNKNOWN > OK. The badge
     * only reads « Fonctionne » when both last night's check and this box agree.
     */
    fun combine(ci: HealthState, local: HealthState): HealthState = when {
        ci == HealthState.KO || local == HealthState.KO -> HealthState.KO
        ci == HealthState.UNKNOWN || local == HealthState.UNKNOWN -> HealthState.UNKNOWN
        else -> HealthState.OK
    }

    /** KO if the latest catalogue or Flux outcome failed, OK if any outcome exists, else UNKNOWN. */
    fun localState(local: LocalHealth): HealthState {
        val outcomes = listOfNotNull(local.catalogue, local.stream)
        return when {
            outcomes.isEmpty() -> HealthState.UNKNOWN
            outcomes.any { !it.ok } -> HealthState.KO
            else -> HealthState.OK
        }
    }

    fun ciState(ci: CiHealth?): HealthState = ci?.state ?: HealthState.UNKNOWN
}

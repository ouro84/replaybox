package com.replaybox.healthcheck

import com.replaybox.provider.rmc.RmcHttp
import com.replaybox.provider.rmc.RmcParsers
import com.replaybox.provider.rmc.RmcProvider

/**
 * The RMC+ catalogue without an account: the home page instead of the whole refresh (calls must stay
 * few, SPEC « Provider RMC+ »), then the first of [MAX_SHOWS] Programmes with an Épisode. 4 requests at
 * most. A Flux needs an account: none is asked.
 */
class RmcProbe : ProviderProbe() {
    override val name = "rmc"
    override val label = "RMC+ — catalogue (anonyme)"

    override suspend fun run(steps: Steps): String {
        val http = RmcHttp()
        val provider = RmcProvider(http, token = { null }, localSearch = { emptyList() })
        val shows = steps.step("shows") {
            RmcParsers.rails(http.page(RmcHttp.HOME)).flatMap { it.tiles }.distinctBy { it.id }
                .ifEmpty { error("no Programme on the home page") }
        }
        var lastFailure: StepFailed? = null
        for (show in shows.take(MAX_SHOWS)) {
            try {
                val season = steps.step("seasons") {
                    provider.seasons(show.id).firstOrNull() ?: error("no Saison for ${show.title}")
                }
                val episode = steps.step("episodes") {
                    provider.episodes(season.id).firstOrNull() ?: error("no Épisode for ${show.title}")
                }
                return "${show.title} — ${episode.title}"
            } catch (failure: StepFailed) {
                println("[rmc] ${show.title}: ${failure.step} — ${failure.message}")
                lastFailure = failure
            }
        }
        val last = lastFailure ?: StepFailed("shows", "no Programme to try")
        throw StepFailed(last.step, "no Épisode in the first $MAX_SHOWS Programmes; last failure: ${last.message}", last)
    }

    private companion object {
        const val MAX_SHOWS = 3
    }
}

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
        for (show in shows.take(MAX_SHOWS)) {
            val season = steps.step("seasons") { provider.seasons(show.id).firstOrNull() } ?: continue
            val episode = steps.step("episodes") { provider.episodes(season.id).firstOrNull() } ?: continue
            return "${show.title} — ${episode.title}"
        }
        return steps.step("episodes") { error("no Épisode in the first $MAX_SHOWS Programmes") }
    }

    private companion object {
        const val MAX_SHOWS = 3
    }
}

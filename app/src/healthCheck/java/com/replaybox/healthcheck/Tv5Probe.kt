package com.replaybox.healthcheck

import com.replaybox.provider.tv5monde.Tv5Http
import com.replaybox.provider.tv5monde.Tv5HttpException
import com.replaybox.provider.tv5monde.Tv5Parsers
import com.replaybox.provider.tv5monde.Tv5Provider
import com.replaybox.provider.tv5monde.Tv5Type
import java.time.Instant

/**
 * TV5MONDE+, catalogue only: one listing page instead of the whole refresh (calls must stay few, SPEC
 * « Provider TV5MONDE+ »), then the Saisons and Épisodes of its first Programme that has any among
 * [MAX_SHOWS]: 18 requests at most, retries included.
 *
 * No session is opened and no Flux asked for: a green night says nothing about playback. A 403 may be
 * about the address of the runner: the night counts as not checked.
 */
class Tv5Probe : ProviderProbe() {
    override val name = "tv5monde"
    override val label = "TV5MONDE+ (catalogue)"

    override suspend fun run(steps: Steps): String {
        val http = Tv5Http()
        val provider = Tv5Provider(http)
        val shows = steps.ask("shows") {
            val body = http.listing(Tv5Type.TV_SHOW, 1)
            http.parsed { Tv5Parsers.page(body, Instant.now()) }.shows.ifEmpty { error("empty listing page") }
        }
        for (show in shows.take(MAX_SHOWS)) {
            // Empty when it left since the listing: the next one is tried.
            val season = steps.ask("seasons") { provider.seasons(show.id).firstOrNull() } ?: continue
            val episodes = steps.ask("episodes") { provider.episodes(season.id).ifEmpty { error("a Saison without an Épisode") } }
            return "${show.title} → ${episodes.size} Épisodes"
        }
        throw StepFailed("seasons", "no Saison in ${shows.take(MAX_SHOWS).joinToString { it.title }}")
    }

    private suspend fun <T> Steps.ask(name: String, block: suspend () -> T): T = try {
        step(name, block)
    } catch (failure: StepFailed) {
        if ((failure.cause as? Tv5HttpException)?.code == 403) throw NotChecked("$name: HTTP 403")
        throw failure
    }

    private companion object {
        const val MAX_SHOWS = 8
    }
}

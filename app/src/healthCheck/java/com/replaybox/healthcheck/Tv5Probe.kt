package com.replaybox.healthcheck

import com.replaybox.provider.tv5monde.Tv5Http
import com.replaybox.provider.tv5monde.Tv5Parsers
import com.replaybox.provider.tv5monde.Tv5Provider
import com.replaybox.provider.tv5monde.Tv5Type
import java.time.Instant

/**
 * TV5MONDE+, catalogue only: one listing page instead of the whole refresh (calls must stay few, SPEC
 * « Provider TV5MONDE+ »), then the Saisons and Épisodes of its first Programme that has any among
 * [MAX_SHOWS]: 8 requests at most, retries included.
 *
 * No session is opened and no Flux asked for: a green night says nothing about playback.
 */
class Tv5Probe : ProviderProbe() {
    override val name = "tv5monde"
    override val label = "TV5MONDE+ (catalogue)"

    override suspend fun run(steps: Steps): String {
        val http = Tv5Http()
        val provider = Tv5Provider(http)
        val shows = steps.step("shows") {
            val body = http.listing(Tv5Type.TV_SHOW, 1)
            http.parsed { Tv5Parsers.page(body, Instant.now()) }.shows.ifEmpty { error("empty listing page") }
        }
        for (show in shows.take(MAX_SHOWS)) {
            // Empty when it left since the listing: the next one is tried.
            val season = steps.step("seasons") { provider.seasons(show.id).firstOrNull() } ?: continue
            val episodes = steps.step("episodes") { provider.episodes(season.id).ifEmpty { error("a Saison without an Épisode") } }
            return "${show.title} → ${episodes.size} Épisodes"
        }
        return steps.step("seasons") { error("no Saison in ${shows.take(MAX_SHOWS).joinToString { it.title }}") }
    }

    private companion object {
        const val MAX_SHOWS = 3
    }
}

package com.replaybox.healthcheck

import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.arte.ArteHttp
import com.replaybox.provider.arte.ArteParsers
import com.replaybox.provider.arte.ArteProvider
import java.time.Instant

/**
 * Arte: one listing page instead of the whole refresh (calls must stay few, SPEC « Provider
 * Arte »), then the first of [MAX_SHOWS] lone programmes whose Flux resolves: 10 requests at most.
 *
 * Stops at the manifest URL. GitHub runners are in the US, where many programmes are geoblocked:
 * Arte saying so means the whole chain answered, so it is not a breakdown.
 */
class ArteProbe : ProviderProbe() {
    override val name = "arte"
    override val label = "Arte (anonyme)"

    override suspend fun run(steps: Steps): String {
        val http = ArteHttp()
        val provider = ArteProvider(http)
        val programmes = steps.step("shows") {
            ArteParsers.playable(http.listing("SCI", null, 1).items, Instant.now())
                .filterNot { it.looksLikeEpisode }
                .ifEmpty { error("no lone programme in the SCI listing") }
        }
        var unavailable: String? = null
        for (item in programmes.take(MAX_SHOWS)) {
            val season = steps.step("seasons") { provider.seasons(ArteParsers.showId(item.programId)).first() }
            val episode = steps.step("episodes") {
                provider.episodes(season.id).firstOrNull() ?: error("no Épisode for ${item.title}")
            }
            val stream = steps.step("stream") {
                try {
                    provider.stream(episode.id)
                } catch (answer: ContentUnavailableException) {
                    if (answer.reason != ContentUnavailableException.Reason.GEOBLOCKED) error("${item.title}: ${answer.reason}")
                    null
                }
            }
            if (stream != null) return "${item.title} → ${Manifests.host(stream.manifestUrl)}"
            unavailable = item.title
        }
        return "$unavailable: geoblocked from here, the chain answers"
    }

    private companion object {
        const val MAX_SHOWS = 3
    }
}

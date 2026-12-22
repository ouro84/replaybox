package com.replaybox.healthcheck

import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.arte.ArteHttp
import com.replaybox.provider.arte.ArteParsers
import com.replaybox.provider.arte.ArteProvider
import java.time.Instant

/**
 * Arte: one listing page instead of the whole refresh (calls must stay few, SPEC « Provider
 * Arte »), then the first of [MAX_SHOWS] lone programmes whose Flux resolves: 11 requests at most
 * (the listing page is asked again once after a network error or a 5xx, and so is each program page).
 *
 * Stops at the manifest URL. GitHub runners are in the US, where many programmes are geoblocked:
 * Arte saying so is no breakdown, but no proof that a Flux plays either: the night counts as not
 * checked when no programme does better. One that went offline since the listing gives way to the next.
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
        val answers = ArrayList<String>()
        var geoblocked = false
        for (item in programmes.take(MAX_SHOWS)) {
            val season = steps.step("seasons") { provider.seasons(ArteParsers.showId(item.programId)).first() }
            val episode = steps.step("episodes") { provider.episodes(season.id).firstOrNull() }
            if (episode == null) {
                answers += "${item.title}: gone"
                continue
            }
            val stream = steps.step("stream") {
                try {
                    provider.stream(episode.id)
                } catch (answer: ContentUnavailableException) {
                    geoblocked = geoblocked || answer.reason == ContentUnavailableException.Reason.GEOBLOCKED
                    answers += "${item.title}: ${answer.reason}"
                    null
                }
            }
            if (stream != null) return "${item.title} → ${Manifests.host(stream.manifestUrl)}"
        }
        if (geoblocked) throw NotChecked(answers.joinToString())
        return steps.step("stream") { error("no programme plays: ${answers.joinToString()}") }
    }

    private companion object {
        const val MAX_SHOWS = 3
    }
}

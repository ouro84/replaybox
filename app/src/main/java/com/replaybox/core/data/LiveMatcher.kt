package com.replaybox.core.data

import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.LiveReplay
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** The Programme on air, one the app has a page for. [airing] is null when it gets no Épisode. */
data class LiveMatch(val show: ShowId, val showTitle: String, val airing: Airing?)

/**
 * The Épisode on air, in the replay or not yet: by its [episode] id when the broadcaster gives it,
 * else the one of [show] first broadcast at [startAt] (epoch ms).
 */
data class Airing(val show: ShowId, val episode: EpisodeId?, val startAt: Long) {
    fun isIt(candidate: Episode): Boolean =
        if (episode != null) candidate.id == episode else candidate.broadcastAt?.toEpochMilli() == startAt
}

/**
 * From the Direct to the replay (SPEC « Du Direct au replay », issue #110). Only what is certain: the
 * broadcaster's own ids, or the same Programme at the same time. Never a title.
 */
class LiveMatcher(
    private val catalog: CatalogStore,
    private val channelIds: () -> List<String>,
    private val providerFor: (ShowId) -> Provider,
    /** What the Direct of a Chaîne does not tell itself (Arte's comes from its TV guide). */
    private val guide: suspend (LiveChannelId, LiveProgramme) -> LiveReplay? = { _, _ -> null },
) {
    /** What [programme], on air on [channel], is in the replay; null when that is not certain or cannot be told now. */
    suspend fun match(channel: LiveChannelId, programme: LiveProgramme): LiveMatch? = orNull {
        val replay = programme.replay ?: guide(channel, programme) ?: return@orNull null
        val provider = providerFor(replay.show)
        val listed = listed(provider, provider.currentId(replay.show))
        val show = listed?.id ?: provider.unlistedId(replay.show) ?: return@orNull null
        val title = listed?.title ?: listed(provider, show)?.title ?: provider.knownTitle(show) ?: programme.title
        LiveMatch(show, title, if (replay.hasEpisode) Airing(show, replay.episode, programme.startAt) else null)
    }

    /**
     * The Épisode of [airing] when the page of its Programme has it. A page read less than [maxAgeMs]
     * ago is not read again. Null too when the network failed, or when two Épisodes answer.
     */
    suspend fun episode(airing: Airing, maxAgeMs: Long): Episode? =
        orNull { catalog.findEpisode(providerFor(airing.show), airing.show, maxAgeMs, airing::isIt) }

    private suspend fun listed(provider: Provider, id: ShowId) =
        catalog.listedShow(channelIds(), id) { provider.isSameShow(it, id) }

    private suspend fun <T> orNull(work: suspend () -> T?): T? = try {
        work()
    } catch (_: Exception) {
        coroutineContext.ensureActive()
        null
    }
}

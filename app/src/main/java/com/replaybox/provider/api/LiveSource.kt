package com.replaybox.provider.api

import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream

/**
 * The Direct of one broadcaster, beside its [Provider] (glossary). A Chaîne may come from another
 * broadcaster's Direct: Arte and LCP-Public Sénat are France TV's.
 */
interface LiveSource {
    /** ProviderGroups id; one source per group. */
    val groupId: String

    /** Playable Chaînes only, with their current programme. */
    suspend fun liveChannels(): List<LiveChannel>

    /** Resolves a new Flux on each call: the URL is signed and short-lived, never kept. */
    suspend fun liveStream(channel: LiveChannelId): Stream
}

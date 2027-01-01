package com.replaybox.provider.api

import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream

/** No [LiveSource] asked has ever had [channel]: nothing was asked to the network. */
class UnknownLiveChannelException(channel: LiveChannelId) : IllegalArgumentException("Unknown live Chaîne: ${channel.value}")

/**
 * The Direct of one broadcaster, beside its [Provider] (glossary). A Chaîne may come from another
 * broadcaster's Direct: Arte, LCP-Public Sénat, TV5MONDE and France 24 are France TV's.
 */
interface LiveSource {
    /** ProviderGroups id; one source per group. */
    val groupId: String

    /**
     * Every Chaîne this source can carry, whatever the account, the listing or the hour, and the local
     * antennas chosen now: name and number alone, neither logo nor programme. No network.
     */
    val directory: List<LiveChannel> get() = emptyList()

    /** Playable Chaînes only, with their current programme. */
    suspend fun liveChannels(): List<LiveChannel>

    /**
     * Whether [channel] may be listed before this source answers: a Chaîne stored by an earlier
     * process may need an account that is gone since, or be a local antenna no longer chosen. No network.
     */
    suspend fun offers(channel: LiveChannelId): Boolean = true

    /**
     * Resolves a new Flux on each call: the URL is signed and short-lived, never kept. Throws
     * [UnknownLiveChannelException] for someone else's Chaîne, and an AccountException for one of its
     * own whose account is missing.
     */
    suspend fun liveStream(channel: LiveChannelId): Stream
}

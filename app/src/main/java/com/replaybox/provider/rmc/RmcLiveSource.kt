package com.replaybox.provider.rmc

import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.LiveSource

data class RmcLiveChannel(val id: LiveChannelId, val name: String, val number: Int, val code: String)

class RmcLiveSource(
    override val groupId: String,
    private val http: RmcHttp,
    private val signedIn: suspend () -> Boolean,
    private val token: suspend (refused: String?) -> String?,
    private val now: () -> Long,
) : LiveSource {
    override suspend fun liveChannels(): List<LiveChannel> = TODO("RMC/BFM in Direct")
    override suspend fun liveStream(channel: LiveChannelId): Stream = TODO("RMC/BFM in Direct")
}

object RmcLive {
    val CHANNELS = emptyList<RmcLiveChannel>()
    val ACCOUNT_IDS = emptySet<LiveChannelId>()
}

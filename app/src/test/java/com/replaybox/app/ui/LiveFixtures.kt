package com.replaybox.app.ui

import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.data.LiveChannelStore
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.LiveSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** Answers [channels], at once or when [gate] opens, and counts the requests. */
internal class FakeLiveSource(
    override val groupId: String,
    var channels: List<LiveChannel>,
    var gate: CompletableDeferred<Unit>? = null,
) : LiveSource {
    var requests = 0
    override val directory: List<LiveChannel> = channels.map { it.copy(now = null) }

    override suspend fun liveChannels(): List<LiveChannel> {
        requests++
        gate?.await()
        return channels
    }

    override suspend fun liveStream(channel: LiveChannelId): Stream = error("not played here")
}

internal object NoLiveStore : LiveChannelStore {
    override fun read(): Map<String, List<LiveChannel>> = emptyMap()
    override fun write(channels: Map<String, List<LiveChannel>>) = Unit
}

internal fun liveCatalog(scope: CoroutineScope, vararg sources: LiveSource, elapsed: () -> Long = { 0 }) =
    LiveCatalog(sources.toList(), NoLiveStore, scope, clock = { 1_000 }, elapsed = elapsed, io = Dispatchers.Unconfined)

/** Chaîne `c<number>`, on air with [title], or with no known programme (null). */
internal fun liveChannel(number: Int, title: String? = "Programme $number") = LiveChannel(
    LiveChannelId("c$number"),
    "Chaîne $number",
    number,
    logoUrl = null,
    now = title?.let { LiveProgramme(it, null, startAt = 0, endAt = 3_600_000, imageUrl = null) },
)

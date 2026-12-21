package com.replaybox.provider.api

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.health.InMemoryLocalHealthStore
import com.replaybox.core.health.LiveHealth
import com.replaybox.core.health.LocalHealth
import com.replaybox.core.health.Outcome
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class HealthTrackingLiveSourceTest {

    private val store = InMemoryLocalHealthStore()
    private val arte = LiveChannelId("arte")
    private val flux = Stream("https://cdn.example/arte.m3u8", StreamType.HLS)
    private var now = 1L
    private var error: Exception? = null

    private val tracked = HealthTrackingLiveSource(
        object : LiveSource {
            override val groupId = "francetv"
            override suspend fun liveChannels(): List<LiveChannel> = error?.let { throw it } ?: emptyList()
            override suspend fun liveStream(channel: LiveChannelId): Stream = error?.let { throw it } ?: flux
        },
        store,
    ) { now }

    @Test
    fun `a resolved Flux is a success of its Chaine alone`() = blocking<Unit> {
        now = 42

        assertThat(tracked.liveStream(arte)).isEqualTo(flux)

        assertThat(store.readLive(arte)).isEqualTo(LiveHealth(Outcome(true, 42, null), lastSuccessAt = 42))
        assertThat(store.readLive(LiveChannelId("france-2"))).isEqualTo(LiveHealth(null, null))
    }

    @Test
    fun `a failure passes through, keeps the last success and leaves the Provider badge alone`() {
        blocking { tracked.liveStream(arte) }
        now = 50
        error = IOException("HTTP 503")

        assertThrows(IOException::class.java) { blocking { tracked.liveStream(arte) } }

        assertThat(store.readLive(arte))
            .isEqualTo(LiveHealth(Outcome(false, 50, "IOException: HTTP 503"), lastSuccessAt = 1))
        assertThat(store.read("francetv")).isEqualTo(LocalHealth(null, null))
    }

    @Test
    fun `a zapped Flux and the listing are not recorded`() {
        error = CancellationException("zapped")
        assertThrows(CancellationException::class.java) { blocking { tracked.liveStream(arte) } }
        error = IOException("down")
        assertThrows(IOException::class.java) { blocking { tracked.liveChannels() } }

        assertThat(store.readLive(arte)).isEqualTo(LiveHealth(null, null))
    }
}

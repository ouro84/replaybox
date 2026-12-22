package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.health.CiHealthSource
import com.replaybox.core.health.CiHealthStore
import com.replaybox.core.health.InMemoryLocalHealthStore
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.HealthTrackingLiveSource
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.ServerClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import okhttp3.Headers
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant

/**
 * Last night's status, the device's own success and the catalogue put together as the app does.
 * In the fixture, checked on 2026-12-23 at 02:13:30 UTC, France 3 is down at `liveStream`.
 */
class LiveOutagesTest {

    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val morning = Instant.parse("2026-12-23T08:00:00Z").toEpochMilli()

    /** A box a day late, as after a power cut: its own dates would all come before the check. */
    private var device = morning - 24 * HOUR
    private val clock = ServerClock({ device }, { 0L })
    private val health = InMemoryLocalHealthStore()
    private val store = object : CiHealthStore {
        var saved: String? = null
        override fun read() = saved
        override fun write(body: String) {
            saved = body
        }
    }

    private val source = object : LiveSource {
        override val groupId = "francetv"
        override suspend fun liveChannels(): List<LiveChannel> {
            clock.answered(Headers.headersOf("Date", "Wed, 23 Dec 2026 08:00:00 GMT"))
            return listOf(channel("france-2", 2), channel("france-3", 3))
        }

        override suspend fun liveStream(channel: LiveChannelId) = Stream("https://cdn.example/x.mpd", StreamType.DASH)
    }

    private fun channel(id: String, number: Int) = LiveChannel(LiveChannelId(id), id, number, null, null)

    private val channels = object : LiveChannelStore {
        override fun read() = emptyMap<String, List<LiveChannel>>()
        override fun write(channels: Map<String, List<LiveChannel>>) = Unit
    }

    private fun outages() = LiveOutages(
        CiHealthSource(url = server.url("/healthcheck.json").toString(), clock = clock::now, store = store),
        health,
        clock::now,
    )

    private fun catalog(outages: LiveOutages) = LiveCatalog(
        listOf(HealthTrackingLiveSource(source, health, clock::now)),
        channels,
        scope,
        clock::now,
        elapsed = { 0L },
        hiddenAtStart = outages::stored,
    )

    private fun LiveCatalog.ids() = channels.value.map { it.id.value }

    private fun fixture() = javaClass.getResourceAsStream("/fixtures/healthcheck_status_live.json")!!.readBytes().decodeToString()

    @Before
    fun start() = server.start()

    @After
    fun stop() {
        scope.cancel()
        server.shutdown()
    }

    @Test
    fun `hides the Chaine that is down, and brings it back once it plays here`() = blocking<Unit> {
        repeat(2) { server.enqueue(MockResponse().setBody(fixture())) }
        val outages = outages()
        val catalog = catalog(outages)
        catalog.refresh()

        outages.refresh(catalog)
        assertThat(catalog.ids()).containsExactly("france-2")

        catalog.stream(LiveChannelId("france-3"))
        assertThat(catalog.ids()).containsExactly("france-2", "france-3")
        // The same status read again does not hide it: the success is dated by the server's clock.
        outages.refresh(catalog)
        assertThat(catalog.ids()).containsExactly("france-2", "france-3")
    }

    @Test
    fun `without an answer nothing is hidden, or what the last one said`() = blocking<Unit> {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(404)) }
        val first = outages()
        val catalog = catalog(first)
        catalog.refresh()
        first.refresh(catalog)
        assertThat(catalog.ids()).containsExactly("france-2", "france-3")

        store.saved = fixture()
        val second = outages()
        assertThat(second.stored().map { it.value }).containsExactly("france-3")
        val next = catalog(second)
        next.refresh()
        second.refresh(next)
        assertThat(next.ids()).containsExactly("france-2")
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}

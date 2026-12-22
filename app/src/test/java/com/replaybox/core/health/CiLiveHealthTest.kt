package com.replaybox.core.health

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.model.LiveChannelId
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import java.time.Instant

/**
 * The `live` array of healthcheck.json (SPEC « Santé du Direct »). The fixture is what
 * healthcheck-status.js publishes (checked by healthcheck-live.test.js): France 3 and TF1 are down
 * in Direct, every Provider is fine.
 */
class CiLiveHealthTest {

    private val fixture: String =
        javaClass.getResourceAsStream("/fixtures/healthcheck_status_live.json")!!.bufferedReader().use { it.readText() }

    private val generatedAt = millis("2026-12-23T02:14:03Z")
    private val checkedAt = millis("2026-12-23T02:13:30Z")

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    /** The same file before 1.2.0: no `live` array. */
    private fun withoutLive(): String {
        val cut = fixture.indexOf("\"live\"")
        check(cut > 0) { "no live array in the fixture" }
        return fixture.substring(0, cut).trimEnd().removeSuffix(",") + "}"
    }

    @Test
    fun `1-1-2 reads the same Providers with and without the live array`() {
        val now = generatedAt + HOUR
        val before = CiHealthParserV112.parse(withoutLive(), now)

        assertThat(before.keys).containsAtLeast("tf1", "francetv", "m6")
        assertThat(CiHealthParserV112.parse(fixture, now)).isEqualTo(before)
        // The Chaîne « tf1 » is down in Direct, the Provider « tf1 » is not.
        assertThat(CiHealthParserV112.parse(fixture, now).values.map { it.state }.distinct()).containsExactly(HealthState.OK)
        assertThat(CiHealthParser.parse(fixture, now)).isEqualTo(before)
    }

    @Test
    fun `reads one result per Chaine`() {
        val live = CiHealthParser.parseLive(fixture, generatedAt + HOUR)

        assertThat(live.map { it.channel.value }).containsExactly("france-2", "france-3", "lci", "m6", "tf1").inOrder()
        assertThat(live[1]).isEqualTo(
            CiLiveHealth(
                LiveChannelId("france-3"),
                "francetv",
                CiHealth(HealthState.KO, "liveStream", "FtvHttpException: HTTP 500 for https://k7.ftven.fr/…", checkedAt),
            ),
        )
    }

    @Test
    fun `an old, unreadable or partial file gives no result`() {
        assertThat(CiHealthParser.parseLive(fixture, generatedAt + 48 * HOUR + 1)).isEmpty()
        assertThat(CiHealthParser.parseLive(withoutLive(), generatedAt)).isEmpty()
        assertThat(CiHealthParser.parseLive(null, generatedAt)).isEmpty()
        assertThat(CiHealthParser.parseLive("<html>", generatedAt)).isEmpty()
        val odd = """{"generatedAt": "2026-12-23T02:14:03Z", "live": [
            7, {"ok": false}, {"channel": "lci"}, {"channel": "arte", "ok": false}, {"channel": "lci", "group": "tf1", "ok": true}
        ]}"""
        assertThat(CiHealthParser.parseLive(odd, generatedAt).map { it.channel.value }).containsExactly("lci")
    }

    @Test
    fun `the source reads both arrays from one request, and an error is no result`() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody(fixture))
            val source = CiHealthSource(url = server.url("/healthcheck.json").toString(), clock = { generatedAt })
            blocking {
                assertThat(source.live()).hasSize(5)
                assertThat(source.health()["tf1"]?.state).isEqualTo(HealthState.OK)
            }
            assertThat(server.requestCount).isEqualTo(1)

            server.enqueue(MockResponse().setResponseCode(404))
            val failing = CiHealthSource(url = server.url("/healthcheck.json").toString(), clock = { generatedAt })
            blocking { assertThat(failing.live()).isEmpty() }
        } finally {
            server.shutdown()
        }
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}

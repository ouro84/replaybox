package com.replaybox.provider.tv5monde

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ContentUnavailableException.Reason
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** The anonymous session and the Flux it opens. */
class Tv5StreamTest {
    private val tv5 = FakeTv5()
    private val store = InMemoryTv5SessionStore()
    private var now = TV5_NOW.toEpochMilli()
    private var signIns = 0

    private fun provider() = Tv5Provider(Tv5Http(tv5, retryDelayMs = 0), store) { now }
    private fun stream(provider: Tv5Provider = provider()) = blocking { provider.stream(EpisodeId("tv5:107620193_74079A")) }
    private fun refusal(body: Throwable) = (body as? ContentUnavailableException)?.reason

    /** Sessions « secret-1 », « secret-2 »…; the Flux for those not in [refused]. */
    private fun server(refused: Set<String> = emptySet(), error: () -> IOException = { Tv5HttpException(401, "INVALID_SESSION_TOKEN") }) {
        tv5.answer("/auth/anonymous") { """{"sessionToken":"secret-${++signIns}","expirationDateTime":"2027-01-31T13:00:00Z"}""" }
        tv5.answer("/entitlement/107620193_74079A/") { request ->
            if (request.bearer in refused) throw error()
            if (request.url.contains("/play?")) tv5Fixture("tv5_play.json") else "{}"
        }
    }

    @Test
    fun `an anonymous session, the entitlement, then the Flux`() {
        server()

        assertThat(stream().type).isEqualTo(StreamType.DASH)

        val base = "https://api.tv5mondeplus.com/v2/customer/TV5MONDE/businessunit/TV5MONDEplus"
        assertThat(tv5.urls).containsExactly(
            "$base/auth/anonymous",
            "$base/entitlement/107620193_74079A/entitle",
            "$base/entitlement/107620193_74079A/play?supportedFormats=dash&supportedDrms=widevine",
        ).inOrder()
        assertThat(tv5.requests.map { it.bearer }).containsExactly(null, "secret-1", "secret-1").inOrder()
    }

    @Test
    fun `the sign-in says nothing of this device nor of this app`() {
        server()
        stream()

        val sent = Json.parseToJsonElement(tv5.requests.first().json!!).jsonObject
        assertThat(sent.keys).containsExactly("deviceId", "device")
        assertThat(sent.getValue("deviceId").jsonPrimitive.content).isEqualTo(store.load()!!.deviceId)
        assertThat(java.util.UUID.fromString(store.load()!!.deviceId).version()).isEqualTo(4)
        val device = sent.getValue("device").jsonObject
        assertThat(device.keys).containsExactly("type", "os", "name", "model", "manufacturer", "osVersion", "width", "height")
        for (key in listOf("name", "model", "manufacturer")) assertThat(device.getValue(key).jsonPrimitive.content).isEqualTo("web")
    }

    @Test
    fun `a refused session is renewed once, and the new one is kept`() {
        server(refused = setOf("secret-1"))

        assertThat(stream().licenseUrl).isNotNull()
        assertThat(signIns).isEqualTo(2)

        stream(provider())
        assertThat(signIns).isEqualTo(2)
    }

    @Test
    fun `a second refusal is told, without a third request`() {
        server(refused = setOf("secret-1", "secret-2"))

        val error = assertThrows(Tv5HttpException::class.java) { stream() }

        assertThat(error.isRefusal).isTrue()
        assertThat(tv5.count("/entitle")).isEqualTo(2)
        assertThat(signIns).isEqualTo(2)
    }

    @Test
    fun `a 403 is the session's fault only when it says so`() {
        for (word in listOf("NOT_ENTITLED", "FORBIDDEN", null)) {
            server(refused = setOf("secret-1")) { Tv5HttpException(403, word) }
            assertThrows(Tv5HttpException::class.java) { stream() }
        }
        assertThat(signIns).isEqualTo(1)
        assertThat(tv5.count("/entitle")).isEqualTo(3)

        server(refused = setOf("secret-1")) { Tv5HttpException(403, "INVALID_SESSION_TOKEN") }
        stream()
        assertThat(signIns).isEqualTo(2)
    }

    @Test
    fun `a refusal by country is no reason to sign in again`() {
        server(refused = setOf("secret-1")) { Tv5HttpException(403, "GEO_BLOCKED") }

        assertThat(refusal(assertThrows(ContentUnavailableException::class.java) { stream() })).isEqualTo(Reason.GEOBLOCKED)
        assertThat(signIns).isEqualTo(1)
    }

    @Test
    fun `an Épisode that is gone or over has ended, a session that is over has not`() {
        for (error in listOf(Tv5HttpException(404, "UNKNOWN_ASSET"), Tv5HttpException(403, "LICENSE_EXPIRED"))) {
            server(refused = setOf("secret-1", "secret-2")) { error }
            assertThat(refusal(assertThrows(ContentUnavailableException::class.java) { stream() })).isEqualTo(Reason.EXPIRED)
        }
        assertThat(signIns).isEqualTo(1)
        server(refused = setOf("secret-1")) { Tv5HttpException(401, "SESSION_EXPIRED") }
        stream()
        assertThat(signIns).isEqualTo(2)
    }

    @Test
    fun `a server in trouble is no reason to sign in again`() {
        server(refused = setOf("secret-1")) { Tv5HttpException(503) }

        assertThrows(Tv5HttpException::class.java) { stream() }

        // The player is the one that asks again.
        assertThat(tv5.urls).hasSize(2)
        assertThat(signIns).isEqualTo(1)
    }

    @Test
    fun `nothing secret in an error or in a text`() {
        server()
        tv5.answer("/auth/anonymous") { """{"sessionToken":"secret-9" oops""" }
        val error = assertThrows(IOException::class.java) { stream() }
        assertThat(generateSequence(error as Throwable) { it.cause }.joinToString()).doesNotContain("secret")

        assertThat(Tv5Token("secret", 1).toString()).doesNotContain("secret")
        assertThat(Tv5SavedSession("device-id", Tv5Token("secret", 1)).toString()).doesNotContain("secret")
        assertThat(Tv5SavedSession("device-id", null).toString()).doesNotContain("device-id")
        assertThat(Tv5Request("https://x", bearer = "secret").toString()).doesNotContain("secret")
    }
}

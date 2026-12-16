package com.replaybox.core.handoff

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.sync.SyncCodec
import com.replaybox.core.sync.SyncDocument
import com.replaybox.core.sync.SyncFavorite
import com.replaybox.core.sync.SyncProfile
import org.junit.Test

class HandoffCodecTest {

    private val household = SyncDocument(
        profiles = listOf(
            SyncProfile("foyer", "Foyer", 2, createdAt = 10, updatedAt = 0),
            SyncProfile("zoe", "Zoé", 3, createdAt = 20, updatedAt = 30, favorites = listOf(SyncFavorite("s1", 40, 40))),
        ),
    )

    private val payload = HandoffPayload(
        sync = SyncCodec.encode(household),
        device = HandoffDevice(currentProfileId = "zoe", maxHeight = 720, m6DeviceId = "device-1"),
        credentials = listOf(HandoffCredential("tf1", "a@example.com", "secret-tf1"), HandoffCredential("m6", "b@example.com", "secret-m6")),
    )

    @Test
    fun `a payload survives a round trip`() {
        val decoded = HandoffCodec.decode(HandoffCodec.encode(payload))

        assertThat(decoded).isInstanceOf(HandoffCodec.Decoded.Ok::class.java)
        val ok = decoded as HandoffCodec.Decoded.Ok
        assertThat(ok.payload).isEqualTo(payload)
        assertThat(ok.household).isEqualTo(household.canonical())
    }

    @Test
    fun `the payload carries its format`() {
        assertThat(HandoffCodec.encode(payload)).startsWith("{\"format\":${HandoffCodec.FORMAT},")
    }

    @Test
    fun `a newer payload format is refused`() {
        val text = HandoffCodec.encode(payload).replaceFirst("\"format\":${HandoffCodec.FORMAT}", "\"format\":${HandoffCodec.FORMAT + 1}")

        assertThat(HandoffCodec.decode(text)).isEqualTo(HandoffCodec.Decoded.TooNew(HandoffCodec.FORMAT + 1))
    }

    @Test
    fun `a household document of a newer Sync format is refused`() {
        val newer = payload.copy(sync = SyncCodec.encode(household).replaceFirst("\"format\":1", "\"format\":${SyncCodec.FORMAT + 1}"))

        assertThat(HandoffCodec.decode(HandoffCodec.encode(newer))).isInstanceOf(HandoffCodec.Decoded.TooNew::class.java)
    }

    @Test
    fun `broken payloads are unreadable`() {
        listOf("", "[]", "{}", "{\"format\":1}", "{\"format\":0}", "{\"format\":1,\"sync\":\"nope\"}", "not json").forEach {
            assertThat(HandoffCodec.decode(it)).isInstanceOf(HandoffCodec.Decoded.Unreadable::class.java)
        }
    }

    @Test
    fun `unknown fields are ignored`() {
        val text = HandoffCodec.encode(payload).replaceFirst("{", "{\"later\":true,")

        assertThat(HandoffCodec.decode(text)).isInstanceOf(HandoffCodec.Decoded.Ok::class.java)
    }

    @Test
    fun `no toString shows a credential or the household`() {
        val shown = listOf(payload.toString(), payload.credentials.first().toString(), payload.device.toString(), HandoffCodec.decode(HandoffCodec.encode(payload)).toString())

        shown.forEach { text ->
            listOf("a@example.com", "secret-tf1", "secret-m6", "Zoé", "device-1").forEach { assertThat(text).doesNotContain(it) }
        }
    }
}

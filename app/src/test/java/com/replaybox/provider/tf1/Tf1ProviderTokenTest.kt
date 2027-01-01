package com.replaybox.provider.tf1

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.model.EpisodeId
import org.junit.Assert.assertThrows
import org.junit.Test

/** The TF1+ account in replay: the same tokens as in Direct, asked through [Tf1Provider]'s tokenProvider. */
class Tf1ProviderTokenTest {

    private val http = FakeHttp()

    /** The refused token given with each call. */
    private val asked = mutableListOf<String?>()
    private val provider = Tf1Provider(
        http = Tf1Http(http.client),
        tokenProvider = { refused ->
            asked += refused
            if (refused == null) "kept-token" else "fresh-token"
        },
        log = {},
    )

    private val bearers get() = http.requests.filter { "mediainfocombo" in it.url.encodedPath }.map { it.authorization }

    private fun play() = blocking { provider.stream(EpisodeId("hpi${Tf1Parsers.SEPARATOR}hpi-s05-e08-supernova-15207545")) }

    @Test
    fun `a valid token is asked for once and sent with the only mediainfo`() {
        http.enqueue(200, "tf1_video_by_slug.json")
        http.enqueue(200, "tf1_mediainfo_ok.json")

        assertThat(play().manifestUrl).isNotEmpty()

        assertThat(bearers).containsExactly("Bearer kept-token")
        assertThat(asked).containsExactly(null as String?)
    }

    @Test
    fun `a refused token is renewed, and the second mediainfo carries the new one`() {
        http.enqueue(200, "tf1_video_by_slug.json")
        http.enqueue(200, "tf1_mediainfo_permission_denied.json")
        http.enqueue(200, "tf1_mediainfo_ok.json")

        assertThat(play().manifestUrl).isNotEmpty()

        assertThat(bearers).containsExactly("Bearer kept-token", "Bearer fresh-token").inOrder()
        assertThat(asked).containsExactly(null, "kept-token").inOrder()
    }

    @Test
    fun `an Episode blocked in this region costs one Flux request`() {
        http.enqueue(200, "tf1_video_by_slug.json")
        repeat(2) { http.enqueueBody(200, """{"media":{"error_code":"GEOBLOCKED","error_desc":"Zone"},"delivery":{"code":403}}""") }

        val error = assertThrows(StreamResolutionException::class.java) { play() }

        assertThat(error.geoBlocked).isTrue()
        assertThat(bearers).containsExactly("Bearer kept-token")
    }

    @Test
    fun `a breakdown of the delivery is still asked once more`() {
        http.enqueue(200, "tf1_video_by_slug.json")
        http.enqueue(503)
        http.enqueue(200, "tf1_mediainfo_ok.json")

        assertThat(play().manifestUrl).isNotEmpty()
        assertThat(bearers).hasSize(2)
    }
}

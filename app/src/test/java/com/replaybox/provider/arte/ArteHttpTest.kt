package com.replaybox.provider.arte

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ArteHttpTest {
    private val arte = FakeArte().on("/zones/", EMPTY_ZONE)
    private val http = ArteHttp(arte, retryDelayMs = 0)

    @Test
    fun `never more than four requests at a time`() {
        arte.delayMs = 5
        blocking { coroutineScope { (1..30).map { async { http.listing("CIN", null, it) } }.awaitAll() } }

        assertThat(arte.urls).hasSize(30)
        assertThat(arte.mostParallel).isAtMost(4)
    }

    @Test
    fun `a breakdown is retried once, a refusal never`() {
        for ((error, calls) in listOf(ArteHttpException(503) to 2, IOException("reset") to 2, ArteHttpException(429) to 1, ArteHttpException(403) to 1)) {
            arte.urls.clear()
            arte.fail("/zones/", error)
            assertThrows(IOException::class.java) { blocking { http.listing("CIN", null, 1) } }
            assertThat(arte.urls).hasSize(calls)
        }
    }

    @Test
    fun `an answer that is not JSON is a failed request`() {
        arte.on("/programs/", "<html>portal</html>")
        assertThrows(IOException::class.java) { blocking { http.program("098037-001-A") } }
    }

    @Test
    fun `the Flux is asked once`() {
        arte.fail("/config/")
        assertThrows(IOException::class.java) { blocking { http.config("1-000-A") } }
        assertThat(arte.urls).hasSize(1)
    }

    @Test
    fun `an id from a stored row cannot leave its path`() {
        assertThrows(IllegalArgumentException::class.java) { blocking { http.program("../../x?y=1") } }
        assertThat(arte.urls).isEmpty()
    }

    @Test
    fun `a next link elsewhere is not followed`() {
        assertThat(blocking { http.next("https://example.com/api/emac/v4/fr/web/zones/x") }).isNull()
        assertThat(blocking { http.next("http://api.arte.tv/api/emac/v4/fr/web/zones/x") }).isNull()
        assertThat(blocking { http.next("https://api.arte.tv/api/emac/v4/fr/web/zones/x/content?page=2") }).isNotNull()
        assertThat(arte.urls).hasSize(1)
    }

    @Test
    fun `the query is encoded`() {
        blocking { http.search("l'été & moi", 1) }
        assertThat(arte.urls.single()).endsWith("content?query=l%27%C3%A9t%C3%A9%20%26%20moi&page=1")
    }
}

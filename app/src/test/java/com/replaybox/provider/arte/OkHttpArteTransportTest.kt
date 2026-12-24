package com.replaybox.provider.arte

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** The real transport against a server on this machine. */
class OkHttpArteTransportTest {

    private val server = MockWebServer()

    // The server listens on one address. On Linux localhost has two: after a cut on the first, OkHttp
    // would try the second, and its refusal would hide the cut.
    private val client = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByName("127.0.0.1"))
        })
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
    private val transport = OkHttpArteTransport(client, maxBytes = 100)

    @Before
    fun start() = server.start(InetAddress.getByName("127.0.0.1"), 0)

    @After
    fun stop() = server.shutdown()

    private fun url() = server.url("/x").toString()

    @Test
    fun `an answer comes back with a browser's User-Agent and nothing else about the app`() {
        server.enqueue(MockResponse().setBody("{}"))
        assertThat(blocking { transport.get(url()) }).isEqualTo("{}")
        val request = server.takeRequest()
        assertThat(request.getHeader("User-Agent")).isEqualTo(OkHttpArteTransport.BROWSER_UA)
        assertThat(request.headers.names()).containsExactly("User-Agent", "Host", "Connection", "Accept-Encoding")
    }

    @Test
    fun `an error status carries its code`() {
        server.enqueue(MockResponse().setResponseCode(429))
        assertThat(assertThrows(ArteHttpException::class.java) { blocking { transport.get(url()) } }.code).isEqualTo(429)
    }

    @Test
    fun `a body over the cap is refused, one at the cap is not`() {
        server.enqueue(MockResponse().setBody("x".repeat(101)))
        server.enqueue(MockResponse().setBody("x".repeat(100)))
        assertThrows(IOException::class.java) { blocking { transport.get(url()) } }
        assertThat(blocking { transport.get(url()) }).hasLength(100)
    }

    @Test
    fun `without a connection nothing reached Arte`() {
        val url = url()
        server.shutdown()
        assertThrows(ArteUnreachableException::class.java) { blocking { transport.get(url) } }
        val lost = object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> = throw java.net.UnknownHostException(hostname)
        }
        val noDns = client.newBuilder().dns(lost).build()
        assertThrows(ArteUnreachableException::class.java) {
            blocking { OkHttpArteTransport(noDns).get("http://api.arte.tv/x") }
        }
    }

    @Test
    fun `once connected, a cut or a silence is a failure of Arte's`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val cut = assertThrows(IOException::class.java) { blocking { transport.get(url()) } }
        assertThat(cut).isNotInstanceOf(ArteUnreachableException::class.java)
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val hurried = client.newBuilder().readTimeout(100, TimeUnit.MILLISECONDS).build()
        val silence = assertThrows(IOException::class.java) { blocking { OkHttpArteTransport(hurried).get(url()) } }
        assertThat(silence).isNotInstanceOf(ArteUnreachableException::class.java)
    }

    @Test
    fun `cancelling the caller cancels the call`() = blocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        coroutineScope {
            val pending = async(Dispatchers.IO) { transport.get(url()) }
            server.takeRequest()
            assertThat(client.dispatcher.runningCallsCount()).isEqualTo(1)
            pending.cancelAndJoin()
            assertThat(pending.isCancelled).isTrue()
        }
        val deadline = System.currentTimeMillis() + 2_000
        while (client.dispatcher.runningCallsCount() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertThat(client.dispatcher.runningCallsCount()).isEqualTo(0)
    }

    @Test
    fun `an answer arriving after the caller left is dropped`() = blocking<Unit> {
        server.enqueue(MockResponse().setBody("{}").setHeadersDelay(200, TimeUnit.MILLISECONDS))
        coroutineScope {
            val pending = async(Dispatchers.IO) { transport.get(url()) }
            server.takeRequest()
            pending.cancelAndJoin()
            assertThat(pending.getCompletionExceptionOrNull()).isInstanceOf(CancellationException::class.java)
        }
        // The transport still works for the next one.
        server.enqueue(MockResponse().setBody("[]"))
        assertThat(blocking { transport.get(url()) }).isEqualTo("[]")
    }
}

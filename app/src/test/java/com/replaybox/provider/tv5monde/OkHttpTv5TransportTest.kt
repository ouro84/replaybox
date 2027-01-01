package com.replaybox.provider.tv5monde

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.provider.arte.OkHttpArteTransport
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

/** The real transport against a server on this machine; what it shares with Arte's is tested there. */
class OkHttpTv5TransportTest {

    private val server = MockWebServer()

    // One address, as in OkHttpArteTransportTest: a refusal on a second one would hide the cut.
    private val client = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByName("127.0.0.1"))
        })
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
    private val transport = OkHttpTv5Transport(client, maxBytes = 100)

    @Before
    fun start() = server.start(InetAddress.getByName("127.0.0.1"), 0)

    @After
    fun stop() = server.shutdown()

    private fun url() = server.url("/x").toString()
    private fun send(request: Tv5Request) = blocking { transport.send(request) }
    private fun failure() = assertThrows(Tv5HttpException::class.java) { send(Tv5Request(url())) }

    @Test
    fun `the catalogue is asked as a browser would, without a session`() {
        server.enqueue(MockResponse().setBody("{}"))

        assertThat(send(Tv5Request(url()))).isEqualTo("{}")

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("GET")
        assertThat(request.getHeader("User-Agent")).isEqualTo(OkHttpArteTransport.BROWSER_UA)
        assertThat(request.headers.names()).containsExactly("User-Agent", "Host", "Connection", "Accept-Encoding")
    }

    @Test
    fun `a session goes in its header, a body is JSON`() {
        repeat(2) { server.enqueue(MockResponse().setBody("{}")) }

        send(Tv5Request(url(), bearer = "abc"))
        send(Tv5Request(url(), json = """{"a":1}"""))

        assertThat(server.takeRequest().getHeader("Authorization")).isEqualTo("Bearer abc")
        val post = server.takeRequest()
        assertThat(post.method).isEqualTo("POST")
        assertThat(post.getHeader("Content-Type")).startsWith("application/json")
        assertThat(post.body.readUtf8()).isEqualTo("""{"a":1}""")
    }

    @Test
    fun `an error carries its code and its word, nothing else of its body`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"httpCode":404,"message":"UNKNOWN_ASSET"}"""))
        assertThat(failure().message).isEqualTo("HTTP 404 UNKNOWN_ASSET")

        for (body in listOf("", "<html>secret</html>", """{"message":"session abc refused"}""", "{".repeat(10_000))) {
            server.enqueue(MockResponse().setResponseCode(403).setBody(body))
            assertThat(failure().message).isEqualTo("HTTP 403")
        }
    }

    @Test
    fun `a body over the cap is refused`() {
        server.enqueue(MockResponse().setBody("x".repeat(101)))
        assertThrows(IOException::class.java) { send(Tv5Request(url())) }
    }

    @Test
    fun `without a connection nothing reached TV5MONDE+, once connected a cut is its own failure`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertThat(assertThrows(IOException::class.java) { send(Tv5Request(url())) }).isNotInstanceOf(Tv5UnreachableException::class.java)

        val url = url()
        server.shutdown()
        assertThrows(Tv5UnreachableException::class.java) { send(Tv5Request(url)) }
    }

    @Test
    fun `cancelling the caller cancels the call`() = blocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        coroutineScope {
            val pending = async(Dispatchers.IO) { transport.send(Tv5Request(url())) }
            // Bounded: a transport that sends nothing fails here instead of hanging the suite.
            assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull()
            pending.cancelAndJoin()
        }
        val deadline = System.currentTimeMillis() + 2_000
        while (client.dispatcher.runningCallsCount() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertThat(client.dispatcher.runningCallsCount()).isEqualTo(0)
    }
}

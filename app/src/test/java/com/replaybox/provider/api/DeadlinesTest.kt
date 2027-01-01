package com.replaybox.provider.api

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.replaybox.core.account.MemoryCredentials
import com.replaybox.core.data.blocking
import com.replaybox.provider.francetv.FtvHttp
import com.replaybox.provider.m6.M6Http
import com.replaybox.provider.m6.OkHttpM6AuthTransport
import com.replaybox.provider.tf1.Tf1Auth
import com.replaybox.provider.tf1.Tf1Http
import com.replaybox.provider.tf1.tf1CatalogueIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.InterruptedIOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** How long TF1+, France TV and M6+ may hold a request, against a server on this machine. */
class DeadlinesTest {

    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = clientOf(server)

    /** Every address of a broadcaster leads to [server]. */
    private fun clientOf(server: MockWebServer) = OkHttpClient.Builder()
        .readTimeout(5, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val url = chain.request().url.newBuilder().scheme("http").host("127.0.0.1").port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(url).build())
        }
        .build()

    private fun MockWebServer.listen() = start(InetAddress.getByName("127.0.0.1"), 0)

    private class Ask(val name: String, val send: suspend () -> Any?)

    /** One request of each kind, [withinMs] the deadline of an ordinary one. */
    private fun requests(withinMs: Long): List<Ask> {
        val tf1 = Tf1Http(client, requestMs = withinMs)
        val ftv = FtvHttp(client, requestMs = withinMs)
        return listOf(
            Ask("TF1 catalogue") { tf1.graphql("id", JsonObject(emptyMap())) },
            Ask("TF1 Flux") { tf1.mediainfo("123") },
            Ask("France TV listing") { ftv.channel("france-2") },
            Ask("France TV Flux") { ftv.k7("si") },
            Ask("M6") { M6Http(client, requestMs = withinMs).get("/x") },
            Ask("M6 account") {
                OkHttpM6AuthTransport(client, requestMs = withinMs).execute(Request.Builder().url("https://login-gigya.m6.fr/x").build())
            },
        )
    }

    private suspend fun signIn(client: OkHttpClient, withinMs: Long) =
        Tf1Auth(MemoryCredentials(), scope, client, elapsed = { 0 }, wallClock = { 0 }, requestMs = withinMs)
            .signIn("someone@example.test", "pw")

    @Before
    fun start() = server.listen()

    @After
    fun stop() {
        scope.cancel()
        server.shutdown()
    }

    /** Never silent, so no read timeout stops it, but longer than [SHORT_MS] in all. */
    private fun slow(body: String) = MockResponse().setBody(body.padStart(60)).throttleBody(1, 25, TimeUnit.MILLISECONDS)

    private fun failure(ask: suspend () -> Any?): Throwable? = runCatching { blocking { ask() } }.exceptionOrNull()

    @Test
    fun `an answer that never ends is cut, as a network failure`() {
        for (ask in requests(SHORT_MS)) {
            server.enqueue(slow("{}"))
            assertWithMessage(ask.name).that(failure(ask.send)).isInstanceOf(InterruptedIOException::class.java)
        }
    }

    @Test
    fun `each step of the TF1 sign-in is cut too`() {
        val steps = listOf(
            """{"errorCode":0}""",
            """{"errorCode":0,"userInfo":{"UID":"u","UIDSignature":"s","signatureTimestamp":1}}""",
            """{"token":"t"}""",
        )
        for (late in steps.indices) {
            val own = MockWebServer().apply { listen() }
            steps.forEachIndexed { step, body -> own.enqueue(if (step == late) slow(body) else MockResponse().setBody(body)) }
            assertWithMessage("step $late").that(failure { signIn(clientOf(own), SHORT_MS) })
                .isInstanceOf(InterruptedIOException::class.java)
            own.shutdown()
        }
    }

    @Test
    fun `a big page that is slow but moving is read to its end`() {
        server.enqueue(slow(EMPTY_INDEX))
        assertThat(blocking { tf1CatalogueIndex(Tf1Http(client, requestMs = SHORT_MS)).all() }).isEmpty()
        server.enqueue(slow("""{"collections":[]}"""))
        assertThat(blocking { FtvHttp(client, requestMs = SHORT_MS).program("france-2_x") }).isNotEmpty()
    }

    @Test
    fun `an Index page that was cut is asked again`() {
        val hurried = Tf1Http(client, bigPageMs = SHORT_MS)
        server.enqueue(slow(EMPTY_INDEX))
        repeat(2) { server.enqueue(MockResponse().setBody(EMPTY_INDEX)) }

        assertThat(blocking { tf1CatalogueIndex(hurried).all() }).isEmpty()

        assertThat(server.requestCount).isAtLeast(2)
    }

    @Test
    fun `leaving cancels the request at once, and is no failure`() {
        val all = requests(Deadlines.REQUEST_MS) + listOf(
            Ask("France TV Programme") { FtvHttp(client).program("france-2_x") },
            Ask("TF1 account") { signIn(client, Deadlines.REQUEST_MS) },
        )
        for (ask in all) {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            blocking {
                val pending = scope.async { ask.send() }
                server.takeRequest()
                pending.cancel()
                assertWithMessage(ask.name).that(withTimeoutOrNull(2_000) { pending.join() }).isNotNull()
                assertWithMessage(ask.name).that(pending.getCompletionExceptionOrNull()).isInstanceOf(CancellationException::class.java)
            }
            val deadline = System.currentTimeMillis() + 2_000
            while (client.dispatcher.runningCallsCount() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(5)
            assertWithMessage(ask.name).that(client.dispatcher.runningCallsCount()).isEqualTo(0)
        }
    }

    private companion object {
        const val SHORT_MS = 500L
        const val EMPTY_INDEX = """{"data":{"programs":{"total":0,"items":[]}}}"""
    }
}

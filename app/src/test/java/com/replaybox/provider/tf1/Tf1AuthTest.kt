package com.replaybox.provider.tf1

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.account.MemoryCredentials
import com.replaybox.core.account.fakeJwt
import com.replaybox.core.google.FakeHttp
import com.replaybox.core.google.formFields
import com.replaybox.provider.api.ServerClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The TF1+ sign-in (bootstrap, login, exchange) behind [Tf1Auth]; the rules are AccountSessionTest's. */
class Tf1AuthTest {

    private val http = FakeHttp()
    private val store = MemoryCredentials()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var elapsed = 0L

    // The device's date is years late: nothing may depend on it.
    private val auth = Tf1Auth(store, scope, http.client, elapsed = { elapsed }, wallClock = { 0 })

    private val first = fakeJwt("first", iat = 1_800_000_000, exp = 1_800_043_200)
    private val second = fakeJwt("second", iat = 1_800_000_000, exp = 1_800_043_200)

    @After
    fun tearDown() = scope.cancel()

    private fun accept(token: String) {
        http.enqueue(200, "tf1_auth_bootstrap.json")
        http.enqueueBody(200, """{"errorCode":0,"userInfo":{"UID":"uid","UIDSignature":"signature","signatureTimestamp":1}}""")
        http.enqueueBody(200, """{"token":"$token"}""")
    }

    private fun refuse() {
        http.enqueue(200, "tf1_auth_bootstrap.json")
        http.enqueue(200, "tf1_login_invalid_credentials.json")
    }

    private val logins get() = http.requests.filter { it.url.encodedPath == "/accounts.login" }

    private fun failure(body: suspend () -> Unit) =
        assertThrows(AccountException::class.java) { runBlocking { body() } }.failure

    @Test
    fun `signs in, stores the account and keeps the token`() = runBlocking<Unit> {
        assertThat(auth.token()).isNull()
        accept(first)

        auth.signIn("someone@example.test", "pw-123456")

        assertThat(store.pair).isEqualTo("someone@example.test" to "pw-123456")
        assertThat(auth.hasCredentials()).isTrue()
        assertThat(auth.token()).isEqualTo(first)
        // 12 h less a minute.
        elapsed = 12 * HOUR - MINUTE - 1
        assertThat(auth.token()).isEqualTo(first)
        elapsed++
        accept(second)
        assertThat(auth.token()).isEqualTo(second)
        assertThat(formFields(logins.last().body)["loginID"]).isEqualTo("someone@example.test")
    }

    @Test
    fun `a typing error stores nothing, nor does it replace a good account`() {
        refuse()
        assertThat(failure { auth.signIn("someone@example.test", "typo") }).isEqualTo(AccountFailure.INVALID_CREDENTIALS)
        assertThat(auth.hasCredentials()).isFalse()

        accept(first)
        runBlocking { auth.signIn("someone@example.test", "pw-123456") }
        refuse()
        assertThat(failure { auth.signIn("someone@example.test", "typo") }).isEqualTo(AccountFailure.INVALID_CREDENTIALS)

        assertThat(store.pair).isEqualTo("someone@example.test" to "pw-123456")
        assertThat(runBlocking { auth.token() }).isEqualTo(first)
    }

    @Test
    fun `six Chaines with a refused password make one login`() {
        store.pair = "someone@example.test" to "changed since"
        refuse()
        val source = Tf1LiveSource("tf1", Tf1Http(http.client), ServerClock({ 0 }, { 0 }), auth::token) { Tf1Live.channels(signedIn = true) }

        for (id in Tf1Live.ACCOUNT_IDS) {
            assertThat(failure { source.liveStream(id) }).isEqualTo(AccountFailure.INVALID_CREDENTIALS)
        }

        assertThat(logins).hasSize(1)
        assertThat(http.requests).hasSize(2)
    }

    @Test
    fun `signing out forgets the account and the token`() = runBlocking<Unit> {
        accept(first)
        auth.signIn("someone@example.test", "pw-123456")

        auth.signOut()

        assertThat(auth.hasCredentials()).isFalse()
        assertThat(auth.token()).isNull()
    }

    @Test
    fun `a zap during the sign-in does not lose it, the next Chaine waits for it`() = runBlocking<Unit> {
        store.pair = "someone@example.test" to "pw-123456"
        accept(first)
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        http.onRequest = {
            asked.countDown()
            answer.await(10, TimeUnit.SECONDS)
        }
        val zapped = launch(Dispatchers.IO) { auth.token() }
        assertThat(asked.await(10, TimeUnit.SECONDS)).isTrue()
        zapped.cancel()
        zapped.join()

        val callers = List(2) { async(Dispatchers.IO) { auth.token() } }
        answer.countDown()

        assertThat(callers.map { it.await() }).containsExactly(first, first)
        assertThat(logins).hasSize(1)
    }

    @Test
    fun `an answer without an errorCode is an outage, not a refusal`() {
        store.pair = "someone@example.test" to "pw-123456"
        http.enqueue(200, "tf1_auth_bootstrap.json")
        http.enqueueBody(200, """{"message":"unexpected"}""")

        assertThat(failure { auth.token() }).isEqualTo(AccountFailure.SERVICE)
    }

    @Test
    fun `no error carries the account`() {
        store.pair = "someone@example.test" to "pw-123456"
        val replies = listOf<() -> Unit>(
            { http.enqueue(503) },
            { refuse() },
            {
                http.enqueue(200, "tf1_auth_bootstrap.json")
                http.enqueueBody(200, """{"errorCode":0,"userInfo":{"UID":"uid-secret"}}""")
            },
        )
        for (reply in replies) {
            reply()
            val error = assertThrows(AccountException::class.java) { runBlocking { auth.token() } }
            for (secret in listOf("someone@example.test", "pw-123456", "uid-secret")) {
                assertThat(error.toString()).doesNotContain(secret)
            }
            auth.signOut()
            store.pair = "someone@example.test" to "pw-123456"
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}

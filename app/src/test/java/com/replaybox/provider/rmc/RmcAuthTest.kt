package com.replaybox.provider.rmc

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.account.MemoryCredentials
import com.replaybox.core.account.StoredCredentials
import com.replaybox.core.account.fakeJwt
import com.replaybox.core.google.FakeHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** The RMC+ sign-in, over the answers of 2026-12-31 (SPEC « Compte RMC+ »): names only, no real token. */
class RmcAuthTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http = FakeHttp()
    private val store = MemoryCredentials()
    private var elapsed = 0L
    private val auth = RmcAuth(store, scope, http.client, elapsed = { elapsed }, wallClock = { 0 })

    @After
    fun tearDown() = scope.cancel()

    private fun accept(name: String): String = fakeJwt(name, iat = 1_800_000_000, exp = 1_800_003_600).also {
        http.enqueueBody(200, """{"AuthenticationResult":{"AccessToken":"$it","ExpiresIn":3600,"IdToken":"id","RefreshToken":"refresh","TokenType":"Bearer"},"ChallengeParameters":{}}""")
    }

    private fun refusal(code: Int, body: String): AccountException {
        http.enqueueBody(code, body)
        return assertThrows(AccountException::class.java) { runBlocking { auth.signIn("Someone@Example.test", "pw-123456") } }
    }

    @Test
    fun `signs in as the broadcaster's own page does`() = runBlocking<Unit> {
        val token = accept("a")

        auth.signIn(" Someone@Example.test ", "pw-123456")

        val request = http.requests.single()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.url.toString()).isEqualTo("https://connect.rmcbfm.com/api/gateway")
        assertThat(request.headers["Origin"]).isEqualTo("https://connect.rmcbfm.com")
        assertThat(request.contentType).startsWith("application/json")
        assertThat(Json.parseToJsonElement(request.body)).isEqualTo(
            Json.parseToJsonElement(
                """{"endpoint":"sign_in","payload":{"email":"someone@example.test","password":"pw-123456",
                    "clientId":"1lof3c1vu7mscui8sfaal9qq2j"},"withRawResponse":true}""",
            ),
        )
        assertThat(auth.token()).isEqualTo(token)
        assertThat(store.pair).isEqualTo("someone@example.test" to "pw-123456")
        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `whether there is an account is read once`() = runBlocking<Unit> {
        var reads = 0
        val counted = object : StoredCredentials by store {
            override fun read() = store.read().also { reads++ }
        }
        val auth = RmcAuth(counted, scope, http.client, elapsed = { elapsed }, wallClock = { 0 })

        repeat(3) { assertThat(auth.hasCredentials()).isFalse() }
        assertThat(reads).isEqualTo(1)
        accept("a")
        auth.signIn("someone@example.test", "pw-123456")
        assertThat(auth.hasCredentials()).isTrue()
        auth.signOut()
        assertThat(auth.hasCredentials()).isFalse()
        assertThat(reads).isEqualTo(1)
    }

    @Test
    fun `a sign-in is told once it is done, a renewal is not`() = runBlocking<Unit> {
        var told = 0
        val auth = RmcAuth(store, scope, http.client, elapsed = { elapsed }, wallClock = { 0 }, onSignedIn = { told++ })

        http.enqueueBody(500, "")
        assertThrows(AccountException::class.java) { runBlocking { auth.signIn("someone@example.test", "pw-123456") } }
        assertThat(told).isEqualTo(0)
        accept("a")
        auth.signIn("someone@example.test", "pw-123456")
        elapsed = 60 * 60_000L
        accept("b")
        auth.token()

        assertThat(told).isEqualTo(1)
    }

    @Test
    fun `without an account there is no token and nothing is asked`() = runBlocking<Unit> {
        assertThat(auth.token()).isNull()
        assertThat(http.requests).isEmpty()
    }

    @Test
    fun `the token serves for its hour, then the stored account signs in again`() = runBlocking<Unit> {
        val first = accept("a")
        auth.signIn("someone@example.test", "pw-123456")
        elapsed = 58 * 60_000L
        assertThat(auth.token()).isEqualTo(first)

        elapsed = 60 * 60_000L
        val second = accept("b")

        assertThat(auth.token()).isEqualTo(second)
    }

    @Test
    fun `a refused password is the account's fault, and nothing is stored`() {
        for (type in listOf("NotAuthorizedException", "com.amazonaws.cognito#NotAuthorizedException", "UserNotFoundException")) {
            assertThat(refusal(400, """{"__type":"$type","message":"Incorrect username or password."}""").failure)
                .isEqualTo(AccountFailure.INVALID_CREDENTIALS)
        }
        assertThat(store.pair).isNull()
    }

    @Test
    fun `too many attempts lock the account for a while`() {
        val answers = listOf(
            """{"__type":"TooManyRequestsException","message":"x"}""",
            """{"__type":"LimitExceededException","message":"x"}""",
            """{"__type":"NotAuthorizedException","message":"Password attempts exceeded"}""",
        )
        for (answer in answers) assertThat(refusal(400, answer).failure).isEqualTo(AccountFailure.ACCOUNT_LOCKED)
    }

    @Test
    fun `any other refusal keeps its code`() {
        val origin = refusal(403, """{"error":"CSRF_ORIGIN_REJECTED"}""")
        assertThat(origin.failure).isEqualTo(AccountFailure.REJECTED)
        assertThat(origin.code).isEqualTo("CSRF_ORIGIN_REJECTED")

        val challenge = refusal(200, """{"ChallengeName":"NEW_PASSWORD_REQUIRED","Session":"s"}""")
        assertThat(challenge.failure).isEqualTo(AccountFailure.REJECTED)
        assertThat(challenge.code).isEqualTo("NEW_PASSWORD_REQUIRED")
    }

    @Test
    fun `an unusable answer is the service's fault`() {
        for ((code, body) in listOf(502 to "<html>", 200 to "{}", 200 to "[]", 500 to """{"__type":"InternalErrorException"}""")) {
            assertThat(refusal(code, body).failure).isEqualTo(AccountFailure.SERVICE)
        }
    }

    @Test
    fun `without network nothing is stored, and the next try asks again`() = runBlocking<Unit> {
        http.enqueueOffline()
        assertThrows(IOException::class.java) { runBlocking { auth.signIn("someone@example.test", "pw-123456") } }
        assertThat(store.pair).isNull()

        store.pair = "someone@example.test" to "pw-123456"
        http.enqueueOffline()
        assertThrows(IOException::class.java) { runBlocking { auth.token() } }
        val token = accept("a")
        assertThat(auth.token()).isEqualTo(token)
    }

    @Test
    fun `no error tells the e-mail, the password or the broadcaster's text`() {
        val error = refusal(400, """{"__type":"NotAuthorizedException","message":"no someone@example.test / pw-123456"}""")

        assertThat(error.message).doesNotContain("example.test")
        assertThat(error.message).doesNotContain("pw-123456")
    }
}

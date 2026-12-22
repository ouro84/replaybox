package com.replaybox.provider.m6

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.account.MemoryCredentials
import com.replaybox.core.account.fakeJwt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The M6+ sign-in session over a fake transport (zero network): Gigya → getJwt cached until
 * its end, upfront-token with one JWT refresh on 401/498. Bodies are the `_shape` fixtures
 * (shapes from the catchup-tv-and-more source, not recorded responses).
 */
class M6AuthTest {

    private class FakeTransport : M6AuthTransport {
        val calls = mutableListOf<String>()
        var loginBody = M6Fixtures.text("m6_auth_login_shape.json")
        val upfrontCodes = ArrayDeque<Int>()
        val upfrontPaths = mutableListOf<String>()
        val bearers = mutableListOf<String?>()

        /** Holds the login back, to act during a sign-in. */
        var gate: CompletableDeferred<Unit>? = null

        /** The JWT of each getJwt, each its own, for 30 min. */
        val jwts = mutableListOf<String>()

        override suspend fun execute(request: Request): M6AuthResponse {
            val host = request.url.host
            calls += when {
                host == "login-gigya.m6.fr" -> "login"
                request.url.encodedPath.endsWith("/getJwt") -> "getJwt"
                request.url.encodedPath.endsWith("/upfront-token") -> "upfront"
                else -> error("unexpected ${request.url}")
            }
            if (calls.last() == "upfront") {
                upfrontPaths += request.url.encodedPath
                bearers += request.header("Authorization")
            }
            val call = calls.last()
            return when (call) {
                "login" -> {
                    withContext(NonCancellable) { gate?.await() }
                    M6AuthResponse(200, "jsonp_3bbusffr388pem4($loginBody);")
                }
                "getJwt" -> {
                    jwts += fakeJwt("jwt-${jwts.size + 1}", iat = 1_800_000_000, exp = 1_800_001_800)
                    M6AuthResponse(200, """{"token":"${jwts.last()}"}""")
                }
                else -> {
                    val code = upfrontCodes.removeFirstOrNull() ?: 200
                    if (code == 200) {
                        M6AuthResponse(200, M6Fixtures.text("m6_auth_upfront_shape.json"))
                    } else {
                        M6AuthResponse(code, M6Fixtures.text("m6_auth_upfront_invalid_jwt.json"))
                    }
                }
            }
        }
    }

    private val logs = mutableListOf<String>()
    private var elapsed = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    // The device's date is years late: nothing may depend on it.
    private fun auth(credentials: MemoryCredentials, transport: FakeTransport) = M6Auth(
        credentials,
        scope,
        deviceId = { "device-1" },
        transport = transport,
        elapsed = { elapsed },
        wallClock = { 0 },
        log = { logs += it },
    )

    private fun signedIn(transport: FakeTransport) = auth(MemoryCredentials("someone@example.test" to "pw-123456"), transport)

    @Test
    fun signInStoresCredentialsOnlyAfterTheChainSucceeds() = runBlocking<Unit> {
        val credentials = MemoryCredentials()
        val transport = FakeTransport()
        val auth = auth(credentials, transport)
        assertThat(auth.hasCredentials()).isFalse()
        auth.signIn("someone@example.test", "pw-123456")
        assertThat(credentials.pair).isEqualTo("someone@example.test" to "pw-123456")
        assertThat(auth.hasCredentials()).isTrue()
        assertThat(auth.storedEmail()).isEqualTo("someone@example.test")
        assertThat(transport.calls).containsExactly("login", "getJwt").inOrder()
    }

    @Test
    fun refusedSignInStoresNothing() = runBlocking<Unit> {
        val credentials = MemoryCredentials()
        val transport = FakeTransport().apply { loginBody = M6Fixtures.text("m6_auth_login_error_shape.json") }
        val auth = auth(credentials, transport)
        val error = assertThrows(AccountException::class.java) { runBlocking { auth.signIn("someone@example.test", "bad") } }
        assertThat(error.failure).isEqualTo(AccountFailure.INVALID_CREDENTIALS)
        assertThat(credentials.pair).isNull()
        assertThat(auth.hasCredentials()).isFalse()
        assertThat(transport.calls).containsExactly("login")
    }

    @Test
    fun upfrontTokenReusesTheCachedJwt() = runBlocking<Unit> {
        val transport = FakeTransport()
        val auth = signedIn(transport)
        assertThat(auth.upfrontToken("m6replay", "clip_1")).isEqualTo("upfront-shape-token")
        assertThat(auth.upfrontToken("w9replay", "clip_2")).isEqualTo("upfront-shape-token")
        assertThat(transport.calls).containsExactly("login", "getJwt", "upfront", "upfront").inOrder()
    }

    @Test
    fun expiredJwtSignsInAgain() = runBlocking<Unit> {
        val transport = FakeTransport()
        val auth = signedIn(transport)
        auth.upfrontToken("m6replay", "clip_1")
        elapsed = 29 * MINUTE - 1
        auth.upfrontToken("m6replay", "clip_1")
        assertThat(transport.jwts).hasSize(1)
        elapsed++
        auth.upfrontToken("m6replay", "clip_1")
        assertThat(transport.calls)
            .containsExactly("login", "getJwt", "upfront", "upfront", "login", "getJwt", "upfront").inOrder()
    }

    @Test
    fun rejectedJwtIsRefreshedOnce() = runBlocking<Unit> {
        for (code in listOf(401, 498)) {
            val transport = FakeTransport()
            val auth = signedIn(transport)
            auth.upfrontToken("m6replay", "clip_1")
            elapsed += MINUTE
            transport.calls.clear()
            transport.upfrontCodes += code
            assertThat(auth.upfrontToken("m6replay", "clip_1")).isEqualTo("upfront-shape-token")
            assertThat(transport.calls).containsExactly("upfront", "login", "getJwt", "upfront").inOrder()
            assertThat(transport.bearers.takeLast(2)).isEqualTo(transport.jwts.map { "Bearer $it" })
        }
    }

    @Test
    fun aJwtJustMadeIsNotRenewed() = runBlocking<Unit> {
        val transport = FakeTransport().apply { upfrontCodes += 498 }
        val error = assertThrows(AccountException::class.java) {
            runBlocking { signedIn(transport).liveUpfrontToken("dashcenc_M6") }
        }
        assertThat(error.failure).isEqualTo(AccountFailure.REJECTED)
        assertThat(transport.calls).containsExactly("login", "getJwt", "upfront").inOrder()
    }

    @Test
    fun aRefusedPasswordIsSentOnce() = runBlocking<Unit> {
        val transport = FakeTransport().apply { loginBody = M6Fixtures.text("m6_auth_login_error_shape.json") }
        val auth = signedIn(transport)
        // Four Chaînes, then a replay.
        repeat(4) {
            val error = assertThrows(AccountException::class.java) { runBlocking { auth.liveUpfrontToken("dashcenc_M6") } }
            assertThat(error.failure).isEqualTo(AccountFailure.INVALID_CREDENTIALS)
        }
        assertThrows(AccountException::class.java) { runBlocking { auth.upfrontToken("m6replay", "clip_1") } }
        assertThat(transport.calls).containsExactly("login")
    }

    @Test
    fun aZapDuringTheSignInDoesNotLoseIt() = runBlocking<Unit> {
        val transport = FakeTransport().apply { gate = CompletableDeferred() }
        val auth = signedIn(transport)
        val zapped = launch { auth.liveUpfrontToken("dashcenc_M6") }
        yield()
        zapped.cancel()
        zapped.join()

        val callers = List(2) { async { auth.liveUpfrontToken("dashcenc_W9") } }
        yield()
        transport.gate!!.complete(Unit)

        assertThat(callers.map { it.await() }.distinct()).containsExactly("upfront-shape-token")
        assertThat(transport.calls.filter { it != "upfront" }).containsExactly("login", "getJwt").inOrder()
        assertThat(transport.calls.count { it == "upfront" }).isEqualTo(2)
    }

    @Test
    fun aSignOutDuringTheSignInWins() = runBlocking<Unit> {
        val transport = FakeTransport().apply { gate = CompletableDeferred() }
        val auth = signedIn(transport)
        val caller = async { runCatching { auth.liveUpfrontToken("dashcenc_M6") }.exceptionOrNull() }
        yield()
        auth.signOut()
        transport.gate!!.complete(Unit)

        assertThat((caller.await() as AccountException).failure).isEqualTo(AccountFailure.NOT_SIGNED_IN)
        assertThat(auth.hasCredentials()).isFalse()
        assertThat(transport.calls).doesNotContain("upfront")
    }

    @Test
    fun aSecondRejectionFails() = runBlocking<Unit> {
        val transport = FakeTransport()
        val auth = signedIn(transport)
        auth.upfrontToken("m6replay", "clip_1")
        elapsed = MINUTE
        transport.upfrontCodes += listOf(401, 401)
        val error = assertThrows(AccountException::class.java) { runBlocking { auth.upfrontToken("m6replay", "clip_1") } }
        assertThat(error.failure).isEqualTo(AccountFailure.SERVICE)
        assertThat(error.code).isEqualTo("401")
        assertThat(transport.calls.count { it == "upfront" }).isEqualTo(3)
    }

    @Test
    fun otherUpfrontErrorsAreNotRetried() = runBlocking<Unit> {
        val transport = FakeTransport().apply { upfrontCodes += 403 }
        val auth = signedIn(transport)
        assertThrows(AccountException::class.java) { runBlocking { auth.upfrontToken("m6replay", "clip_1") } }
        assertThat(transport.calls).containsExactly("login", "getJwt", "upfront").inOrder()
    }

    @Test
    fun withoutCredentialsTheTokenIsNotSignedIn() = runBlocking<Unit> {
        val transport = FakeTransport()
        val auth = auth(MemoryCredentials(), transport)
        val error = assertThrows(AccountException::class.java) { runBlocking { auth.upfrontToken("m6replay", "clip_1") } }
        assertThat(error.failure).isEqualTo(AccountFailure.NOT_SIGNED_IN)
        assertThat(transport.calls).isEmpty()
    }

    @Test
    fun signOutForgetsCredentialsAndSession() = runBlocking<Unit> {
        val credentials = MemoryCredentials()
        val transport = FakeTransport()
        val auth = auth(credentials, transport)
        auth.signIn("someone@example.test", "pw-123456")
        auth.signOut()
        assertThat(credentials.pair).isNull()
        assertThat(auth.hasCredentials()).isFalse()
        assertThrows(AccountException::class.java) { runBlocking { auth.upfrontToken("m6replay", "clip_1") } }
    }

    @Test
    fun logsCarryStepsAndStatusesOnly() = runBlocking<Unit> {
        val transport = FakeTransport()
        val auth = auth(MemoryCredentials(), transport)
        auth.signIn("someone@example.test", "pw-123456")
        elapsed = MINUTE
        transport.upfrontCodes += 498
        auth.upfrontToken("m6replay", "clip_1")
        assertThat(logs).isNotEmpty()
        val joined = logs.joinToString("\n")
        assertNoSecret(transport)
        assertThat(joined).contains("gigya login: HTTP 200")
        assertThat(joined).contains("getJwt: HTTP 200")
        assertThat(joined).contains("upfront-token m6replay: HTTP 498")
    }

    /** Neither the account, nor a token, nor an id in what was logged. */
    private fun assertNoSecret(transport: FakeTransport) {
        val joined = logs.joinToString("\n")
        val secrets = listOf("someone@example.test", "pw-123456", "uid-shape-0001", "signature-shape", "eyJ", "upfront-shape-token", "device-1")
        for (secret in secrets + transport.jwts) assertThat(joined).doesNotContain(secret)
    }

    @Test
    fun liveTokenIsAskedAnewEachTime() = runBlocking<Unit> {
        val transport = FakeTransport()
        val auth = signedIn(transport)
        repeat(2) { assertThat(auth.liveUpfrontToken("dashcenc_M6")).isEqualTo("upfront-shape-token") }
        assertThat(transport.calls).containsExactly("login", "getJwt", "upfront", "upfront").inOrder()
        assertThat(transport.upfrontPaths.last()).isEqualTo(
            "/v1/customers/m6web/platforms/m6group_web/services/6play/users/uid-shape-0001/live/dashcenc_M6/upfront-token",
        )
    }

    @Test
    fun aRefusedLiveTokenIsTheAccountsFault() = runBlocking<Unit> {
        val expected = listOf(
            listOf(498, 498) to AccountFailure.REJECTED,
            listOf(401, 401) to AccountFailure.REJECTED,
            listOf(403) to AccountFailure.NOT_ALLOWED,
            listOf(503) to AccountFailure.SERVICE,
        )
        for ((codes, failure) in expected) {
            val transport = FakeTransport()
            val auth = signedIn(transport)
            auth.liveUpfrontToken("dashcenc_M6")
            elapsed += MINUTE
            transport.upfrontCodes += codes
            val error = assertThrows(AccountException::class.java) { runBlocking { auth.liveUpfrontToken("dashcenc_M6") } }
            assertThat(error.failure).isEqualTo(failure)
            assertThat(error.code).isEqualTo(codes.last().toString())
            assertThat(transport.upfrontCodes).isEmpty()
            assertThat(logs).isNotEmpty()
            assertNoSecret(transport)
        }
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}

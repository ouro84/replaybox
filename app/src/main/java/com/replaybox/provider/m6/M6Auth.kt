package com.replaybox.provider.m6

import android.os.SystemClock
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.account.AccountSession
import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.account.StoredCredentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** An auth-chain answer: HTTP status and body. */
data class M6AuthResponse(val code: Int, val body: String) {
    val ok: Boolean get() = code in 200..299
}

/** The network seam of [M6Auth]: OkHttp on the box, a fake in unit tests. */
fun interface M6AuthTransport {
    suspend fun execute(request: Request): M6AuthResponse
}

class OkHttpM6AuthTransport(private val client: OkHttpClient = defaultClient()) : M6AuthTransport {
    override suspend fun execute(request: Request): M6AuthResponse = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { M6AuthResponse(it.code, it.body?.string().orEmpty()) }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * M6+ account (Paramètres > M6+): Gigya sign-in, then the 6cloud JWT, then one upfront token
 * per Flux for the drmtoday licence. SOURCED from catchup-tv-and-more `6play.py` @ fa49e5a0 and
 * measured end to end on the box, on 2026-11-07 in replay and on 2026-12-22 in Direct (SPEC
 * §Provider M6+, « Direct M6+ »).
 *
 * 1. [M6AuthApi.loginRequest] → UID, UIDSignature, signatureTimestamp.
 * 2. [M6AuthApi.jwtRequest] with that identity and [deviceId] → JWT, kept for its
 *    lifetime less a minute ([AccountSession]). A refresh is a full sign-in: the Gigya signature is
 *    time-stamped.
 * 3. [upfrontToken] per Épisode; on 401/498 the JWT is refreshed once.
 *
 * Credentials are stored only once the chain up to the JWT succeeds, so a wrong password never
 * makes the M6 Chaînes appear. [log] receives step names and HTTP statuses only: never the
 * e-mail, password, UID, signature, device id or a token.
 */
class M6Auth(
    store: StoredCredentials,
    /** Outlives the screens: a sign-in goes on when its caller zaps away. */
    scope: CoroutineScope,
    /** Random UUID persisted once per install (not a secret), sent as `x-auth-device-id`. */
    private val deviceId: () -> String,
    private val transport: M6AuthTransport = OkHttpM6AuthTransport(),
    elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = { message -> android.util.Log.i(TAG, message) },
) : ProviderAccount {

    private data class Session(val uid: String, val jwt: String)

    private val store = RememberedPresence(store)
    private val session = AccountSession(this.store, scope, elapsed, ::authenticate)

    override fun hasCredentials(): Boolean = store.present()

    override fun storedEmail(): String? = store.read()?.first

    override suspend fun signIn(email: String, password: String) {
        session.signIn(email, password)
        log("sign-in: done")
    }

    override fun signOut() {
        session.signOut()
        log("sign-out")
    }

    /**
     * Upfront token of [clipId] on the Chaîne's [serviceCode], the `x-dt-auth-token` of the
     * drmtoday licence. The source hard-codes service `m6replay`; this uses the real one, like
     * the web app (the spike tells which the server wants).
     */
    suspend fun upfrontToken(serviceCode: String, clipId: String): String {
        val response = upfront(serviceCode) { uid, jwt -> M6AuthApi.upfrontRequest(serviceCode, uid, clipId, jwt) }
        if (!response.ok) {
            throw AccountException(AccountFailure.SERVICE, "M6 upfront-token HTTP ${response.code}", response.code.toString())
        }
        return M6AuthApi.parseToken(response.body, "upfront-token")
    }

    /**
     * Upfront token of the Direct for [contentId] (`dashcenc_M6`). To ask again before each
     * preparation of a player: drmtoday refused a token used before (SPEC « Direct M6+ »).
     */
    suspend fun liveUpfrontToken(contentId: String): String {
        val response = upfront("live") { uid, jwt -> M6AuthApi.liveUpfrontRequest(uid, contentId, jwt) }
        if (!response.ok) {
            val failure = when (response.code) {
                401, 498 -> AccountFailure.REJECTED
                403 -> AccountFailure.NOT_ALLOWED
                else -> AccountFailure.SERVICE
            }
            throw AccountException(failure, "M6 live upfront-token HTTP ${response.code}", response.code.toString())
        }
        return M6AuthApi.parseToken(response.body, "live upfront-token")
    }

    /** One upfront-token request, sent once more with a new JWT when the first is refused. */
    private suspend fun upfront(what: String, request: (uid: String, jwt: String) -> Request): M6AuthResponse {
        val current = signedIn()
        val response = transport.execute(request(current.uid, current.jwt))
        log("upfront-token $what: HTTP ${response.code}")
        if (response.code != 401 && response.code != 498) return response
        val renewed = signedIn(refused = current)
        // Too young to renew: the same JWT would get the same answer.
        if (renewed == current) return response
        return transport.execute(request(renewed.uid, renewed.jwt))
            .also { log("upfront-token $what (after JWT refresh): HTTP ${it.code}") }
    }

    private suspend fun signedIn(refused: Session? = null): Session = session.get(refused)
        ?: throw AccountException(AccountFailure.NOT_SIGNED_IN, "M6+ account not signed in")

    private suspend fun authenticate(email: String, password: String): AccountSession.Fresh<Session> {
        val login = transport.execute(M6AuthApi.loginRequest(email, password))
        log("gigya login: HTTP ${login.code}")
        val identity = try {
            M6AuthApi.parseLogin(login.body)
        } catch (error: AccountException) {
            log("gigya login: refused" + (error.code?.let { " errorCode=$it" } ?: ""))
            throw error
        }

        val jwtResponse = transport.execute(M6AuthApi.jwtRequest(identity, deviceId()))
        log("getJwt: HTTP ${jwtResponse.code}")
        if (!jwtResponse.ok) {
            throw AccountException(AccountFailure.SERVICE, "M6 getJwt HTTP ${jwtResponse.code}", jwtResponse.code.toString())
        }
        val jwt = M6AuthApi.parseToken(jwtResponse.body, "getJwt")
        return AccountSession.Fresh(Session(identity.uid, jwt), AccountSession.lifetimeOf(jwt, wallClock))
    }

    companion object {
        const val TAG = "M6Auth"
    }
}

/** [inner], remembering whether it holds an account: Providers.all asks on every access. */
private class RememberedPresence(private val inner: StoredCredentials) : StoredCredentials by inner {
    private var known: Boolean? = null

    @Synchronized
    fun present(): Boolean = known ?: (inner.read() != null).also { known = it }

    @Synchronized
    override fun save(email: String, password: String) {
        inner.save(email, password)
        known = true
    }

    @Synchronized
    override fun clear() {
        inner.clear()
        known = false
    }
}

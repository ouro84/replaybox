package com.replaybox.provider.rmc

import android.os.SystemClock
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.account.AccountSession
import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.account.RememberedPresence
import com.replaybox.core.account.StoredCredentials
import com.replaybox.provider.m6.M6Parsers
import com.replaybox.provider.tf1.Tf1Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * RMC+ account (Paramètres > RMC+): one request to the gateway of the broadcaster's sign-in page,
 * which answers with the tokens of its identity service (Amazon Cognito). SPEC « Compte RMC+ ».
 *
 * The session is the access token, valid an hour; afterwards the stored credentials sign in again.
 * Errors carry the broadcaster's code alone, never its text, the e-mail, the password or a token.
 */
class RmcAuth(
    store: StoredCredentials,
    /** Outlives the screens: a sign-in goes on when its caller zaps away. */
    scope: CoroutineScope,
    private val client: OkHttpClient = RmcHttp.defaultClient(),
    elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** After a sign-in asked by the viewer, not a renewal. */
    private val onSignedIn: () -> Unit = {},
) : ProviderAccount {

    private val store = RememberedPresence(store)
    private val session = AccountSession(this.store, scope, elapsed, ::authenticate)

    override fun hasCredentials(): Boolean = store.present()

    override fun storedEmail(): String? = store.read()?.first

    override suspend fun signIn(email: String, password: String) {
        session.signIn(email.trim().lowercase(), password)
        onSignedIn()
    }

    override fun signOut() = session.signOut()

    /**
     * A valid access token, or null without an account. [refused]: the token RMC+ just turned down
     * ([AccountSession.get]).
     */
    suspend fun token(refused: String? = null): String? = session.get(refused)

    private suspend fun authenticate(email: String, password: String): AccountSession.Fresh<String> = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("endpoint", "sign_in")
            putJsonObject("payload") {
                put("email", email)
                put("password", password)
                put("clientId", CLIENT_ID)
            }
            put("withRawResponse", true)
        }
        val request = Request.Builder().url(GATEWAY)
            .header("User-Agent", Tf1Http.BROWSER_UA)
            // The gateway answers its own page only. On this request alone (Arnaud, 2026-12-31).
            .header("Origin", ORIGIN)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val (status, text) = client.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
        val answer = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: throw unusable(status)
        val token = M6Parsers.str(answer, "AuthenticationResult", "AccessToken") ?: throw refusal(status, answer)
        AccountSession.Fresh(token, AccountSession.lifetimeOf(token, wallClock))
    }

    private fun refusal(status: Int, answer: JsonElement): AccountException {
        // Its own failure, whatever it says: the account has nothing to do with it.
        if (status >= 500) return unusable(status)
        val code = (M6Parsers.str(answer, "__type")?.substringAfterLast('#') ?: M6Parsers.str(answer, "error") ?: M6Parsers.str(answer, "ChallengeName"))
            ?.takeIf { CODE.matches(it) } ?: return unusable(status)
        val failure = when {
            code in LOCKED -> AccountFailure.ACCOUNT_LOCKED
            // Cognito's temporary lock has the code of a wrong password.
            code == WRONG_PASSWORD && "attempts exceeded" in M6Parsers.str(answer, "message").orEmpty() -> AccountFailure.ACCOUNT_LOCKED
            code == WRONG_PASSWORD || code == "UserNotFoundException" -> AccountFailure.INVALID_CREDENTIALS
            else -> AccountFailure.REJECTED
        }
        return AccountException(failure, "RMC+ sign-in refused: $code", code)
    }

    private fun unusable(status: Int) = AccountException(AccountFailure.SERVICE, "RMC+ sign-in HTTP $status", status.toString())

    private companion object {
        const val ORIGIN = "https://connect.rmcbfm.com"
        const val GATEWAY = "$ORIGIN/api/gateway"

        /** Public: the sign-in page sends it for everyone. */
        const val CLIENT_ID = "1lof3c1vu7mscui8sfaal9qq2j"
        const val WRONG_PASSWORD = "NotAuthorizedException"
        val LOCKED = setOf("TooManyRequestsException", "LimitExceededException")

        /** A code goes to the screen and to Santé: a sentence never does. */
        val CODE = Regex("[A-Za-z_]{1,60}")
    }
}

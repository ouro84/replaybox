package com.replaybox.core.google

import android.content.Intent
import android.content.IntentSender
import com.replaybox.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * The « TVs and Limited Input devices » OAuth client of the box sign-in, injected at build time from
 * the `replaybox.oauth.*` Gradle properties. Empty in CI and fresh clones. [toString] hides both values.
 */
data class GoogleOAuthConfig(val tvClientId: String, val tvClientSecret: String) {
    val deviceFlowConfigured: Boolean get() = tvClientId.isNotBlank() && tvClientSecret.isNotBlank()

    override fun toString(): String = "GoogleOAuthConfig(configured=$deviceFlowConfigured)"

    companion object {
        fun fromBuildConfig() = GoogleOAuthConfig(BuildConfig.GOOGLE_TV_CLIENT_ID, BuildConfig.GOOGLE_TV_CLIENT_SECRET)
    }
}

/** The household's Google account on this device, as Paramètres > Synchronisation shows it. */
sealed class GoogleAccountState {
    object SignedOut : GoogleAccountState() {
        override fun toString() = "SignedOut"
    }

    /** [email] is null when Drive's `about` could not be read at sign-in. */
    data class SignedIn(val email: String?, val method: GoogleSignInMethod) : GoogleAccountState()

    /** Google revoked the grant (or the user withdrew it): sign in again; local data is untouched. */
    data class NeedsSignIn(val email: String?, val method: GoogleSignInMethod) : GoogleAccountState()
}

/** Next step of a phone sign-in. */
sealed class PhoneSignInStep {
    /** Signed in (the account had already consented). */
    object Done : PhoneSignInStep() {
        override fun toString() = "Done"
    }

    /**
     * Launch [intentSender] (`ActivityResultContracts.StartIntentSenderForResult`) for the account picker
     * and consent screen, then pass the result `Intent` to [GoogleAccount.completePhoneSignIn].
     */
    data class NeedsConsent(val intentSender: IntentSender) : PhoneSignInStep()
}

/**
 * One Google account per household, scope `drive.appdata` only (ADR 0003). Box: device authorization
 * grant ([startDeviceSignIn] then [completeDeviceSignIn]); phone: the system account picker
 * ([phoneSignIn], [completePhoneSignIn]). The refresh token (box) is kept encrypted by [store]; the
 * access token lives in memory with its expiry and is refreshed on demand by [accessToken]. Tokens are
 * never logged: failures carry short English messages without them.
 *
 * The constructor reads [store] once (an encrypted prefs file) for the initial [state].
 */
class GoogleAccount(
    private val config: GoogleOAuthConfig,
    private val store: GoogleTokenStore,
    private val phone: PhoneAuthorizer?,
    private val http: OkHttpClient = defaultGoogleHttpClient(),
    private val scope: String = GoogleOAuthApi.SCOPE_DRIVE_APPDATA,
    private val now: () -> Long = System::currentTimeMillis,
) : AccessTokens {

    private class CachedToken(val token: String, val expiresAtMs: Long)

    private val oauth = GoogleOAuthClient(http, config.tvClientId, config.tvClientSecret)
    private val mutex = Mutex()
    private var session: StoredGoogleSession? = store.read()
    private var cached: CachedToken? = null

    private val mutableState = MutableStateFlow(stateOf(session))
    val state: StateFlow<GoogleAccountState> = mutableState.asStateFlow()

    /** False in builds without the TV OAuth client (CI, clones): the UI hides the Synchro. */
    val syncAvailable: Boolean get() = config.deviceFlowConfigured

    /** Box, step 1: a code for the user to type at [DeviceCode.verificationUrl] on another device. */
    suspend fun startDeviceSignIn(): GoogleResult<DeviceCode> {
        if (!config.deviceFlowConfigured) {
            return GoogleResult.Err(GoogleFailure.SERVICE, "device sign-in: TV OAuth client not configured in this build")
        }
        return oauth.requestDeviceCode(scope)
    }

    /**
     * Box, step 2: polls until the user approves [code] (up to its 30 min), then signs in. Fails with
     * [GoogleFailure.DENIED], [GoogleFailure.EXPIRED] or [GoogleFailure.OFFLINE]; cancel the coroutine to
     * abort (leaving the account as it was).
     */
    suspend fun completeDeviceSignIn(code: DeviceCode): GoogleResult<Unit> {
        val grant = when (val polled = oauth.awaitDeviceToken(code)) {
            is GoogleResult.Err -> return polled
            is GoogleResult.Ok -> polled.value
        }
        val refreshToken = grant.refreshToken
            ?: return GoogleResult.Err(GoogleFailure.SERVICE, "device token: no refresh_token in the grant")
        signedIn(GoogleSignInMethod.DEVICE_CODE, refreshToken, grant.accessToken, grant.expiresInSeconds * 1000)
        return GoogleResult.Ok(Unit)
    }

    /** Phone, step 1: [PhoneSignInStep.Done] when the account already consented, else the picker to launch. */
    suspend fun phoneSignIn(): GoogleResult<PhoneSignInStep> {
        val phone = phone ?: return GoogleResult.Err(GoogleFailure.SERVICE, "account picker: unavailable")
        val answer = when (val asked = phone.authorize(scope)) {
            is GoogleResult.Err -> return asked
            is GoogleResult.Ok -> asked.value
        }
        return when (answer) {
            is PhoneAuthorization.Granted -> {
                signedIn(GoogleSignInMethod.ACCOUNT_PICKER, null, answer.accessToken, PHONE_TOKEN_LIFETIME_MS)
                GoogleResult.Ok(PhoneSignInStep.Done)
            }
            is PhoneAuthorization.NeedsConsent -> GoogleResult.Ok(PhoneSignInStep.NeedsConsent(answer.intentSender))
        }
    }

    /** Phone, step 2: the result `Intent` of the picker (null when the user backed out). */
    suspend fun completePhoneSignIn(data: Intent?): GoogleResult<Unit> {
        val phone = phone ?: return GoogleResult.Err(GoogleFailure.SERVICE, "account picker: unavailable")
        return phone.fromConsentResult(data).map { granted ->
            signedIn(GoogleSignInMethod.ACCOUNT_PICKER, null, granted.accessToken, PHONE_TOKEN_LIFETIME_MS)
        }
    }

    /**
     * A valid access token: the cached one until [EXPIRY_MARGIN_MS] before its expiry, else a fresh one
     * (box: refresh token; phone: Play services, silently). [forceRefresh] after a 401. A revoked grant
     * moves [state] to [GoogleAccountState.NeedsSignIn] and answers [GoogleFailure.NEEDS_SIGN_IN].
     */
    override suspend fun accessToken(forceRefresh: Boolean): GoogleResult<String> {
        mutex.withLock {
            val current = session ?: return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "token: signed out")
            if (current.needsSignIn) return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "token: sign-in needed")
            val held = cached
            if (!forceRefresh && held != null && held.expiresAtMs - EXPIRY_MARGIN_MS > now()) {
                return GoogleResult.Ok(held.token)
            }
            val fresh: GoogleResult<CachedToken> = when (current.method) {
                GoogleSignInMethod.DEVICE_CODE -> {
                    val refreshToken = current.refreshToken ?: return needsSignIn(current, "token: no refresh token")
                    oauth.refresh(refreshToken).map { CachedToken(it.accessToken, now() + it.expiresInSeconds * 1000) }
                }
                GoogleSignInMethod.ACCOUNT_PICKER -> phoneToken(held?.takeIf { forceRefresh })
            }
            return when (fresh) {
                is GoogleResult.Ok -> {
                    cached = fresh.value
                    GoogleResult.Ok(fresh.value.token)
                }
                is GoogleResult.Err ->
                    if (fresh.failure == GoogleFailure.NEEDS_SIGN_IN) needsSignIn(current, fresh.message) else fresh
            }
        }
    }

    /**
     * Revokes the grant at Google (POST /revoke) and forgets it on this device. Local data (Profils,
     * Progression…) is kept. The sign-out always happens; an [GoogleResult.Err] only says the revocation
     * did not reach Google (offline): the user can still remove Replaybox from their Google account.
     */
    suspend fun signOut(): GoogleResult<Unit> {
        mutex.withLock {
            val current = session
            val revoked: GoogleResult<Unit> = when (current?.method) {
                null -> GoogleResult.Ok(Unit)
                GoogleSignInMethod.DEVICE_CODE -> current.refreshToken?.let { oauth.revoke(it) } ?: GoogleResult.Ok(Unit)
                GoogleSignInMethod.ACCOUNT_PICKER -> {
                    val token = cached?.token ?: (phoneToken(null) as? GoogleResult.Ok)?.value?.token
                    if (token == null) {
                        GoogleResult.Ok(Unit)
                    } else {
                        oauth.revoke(token).also { phone?.clearToken(token) }
                    }
                }
            }
            cached = null
            session = null
            withContext(Dispatchers.IO) { store.clear() }
            mutableState.value = GoogleAccountState.SignedOut
            return revoked
        }
    }

    private suspend fun phoneToken(staleToken: CachedToken?): GoogleResult<CachedToken> {
        val phone = phone ?: return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "account picker: unavailable")
        staleToken?.let { phone.clearToken(it.token) }
        return phone.authorize(scope).andThen { answer ->
            when (answer) {
                is PhoneAuthorization.Granted -> GoogleResult.Ok(CachedToken(answer.accessToken, now() + PHONE_TOKEN_LIFETIME_MS))
                is PhoneAuthorization.NeedsConsent ->
                    GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "account picker: consent needed again")
            }
        }
    }

    private suspend fun signedIn(method: GoogleSignInMethod, refreshToken: String?, accessToken: String, lifetimeMs: Long) {
        val email = when (val about = http.send(DriveApi.aboutRequest(accessToken), "about")) {
            is GoogleResult.Ok -> DriveApi.parseAboutEmail(about.value)
            is GoogleResult.Err -> null
        }
        mutex.withLock {
            val saved = StoredGoogleSession(method, refreshToken, email, needsSignIn = false)
            withContext(Dispatchers.IO) { store.save(saved) }
            session = saved
            cached = CachedToken(accessToken, now() + lifetimeMs)
            mutableState.value = stateOf(saved)
        }
    }

    /** Called under [mutex]: the grant is gone, keep the e-mail for the « reconnect » prompt. */
    private suspend fun needsSignIn(current: StoredGoogleSession, message: String): GoogleResult.Err {
        val updated = current.copy(refreshToken = null, needsSignIn = true)
        withContext(Dispatchers.IO) { store.save(updated) }
        session = updated
        cached = null
        mutableState.value = stateOf(updated)
        return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, message)
    }

    private fun stateOf(session: StoredGoogleSession?): GoogleAccountState = when {
        session == null -> GoogleAccountState.SignedOut
        session.needsSignIn -> GoogleAccountState.NeedsSignIn(session.email, session.method)
        else -> GoogleAccountState.SignedIn(session.email, session.method)
    }

    companion object {
        /** A cached access token is renewed this long before Google's expiry. */
        const val EXPIRY_MARGIN_MS = 60_000L

        /**
         * Play services does not say when its access token expires; it is renewed after this long, and
         * on any 401 (Drive client).
         */
        const val PHONE_TOKEN_LIFETIME_MS = 30 * 60_000L
    }
}

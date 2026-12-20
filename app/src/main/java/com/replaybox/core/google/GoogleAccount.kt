package com.replaybox.core.google

import android.content.Intent
import android.content.IntentSender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** The household's Google account on this device, as Paramètres > Synchronisation shows it. */
sealed class GoogleAccountState {
    object SignedOut : GoogleAccountState() {
        override fun toString() = "SignedOut"
    }

    /** [email] is null when neither Play services nor Drive's `about` said it. [toString] hides it. */
    data class SignedIn(val email: String?) : GoogleAccountState() {
        override fun toString() = "SignedIn"
    }

    /** Google refused the grant (revoked, scope withdrawn): sign in again; local data is untouched. */
    data class NeedsSignIn(val email: String?) : GoogleAccountState() {
        override fun toString() = "NeedsSignIn"
    }
}

/** Next step of a sign-in. */
sealed class SignInStep {
    /** Signed in (the account had already consented). */
    object Done : SignInStep() {
        override fun toString() = "Done"
    }

    /**
     * Launch [intentSender] (`ActivityResultContracts.StartIntentSenderForResult`) for the account picker
     * and consent screen, then pass the result `Intent` to [GoogleAccount.completeSignIn].
     */
    data class NeedsConsent(val intentSender: IntentSender) : SignInStep()
}

/**
 * One Google account per household, scope `drive.appdata` only (ADR 0003), signed in through the Play
 * services account picker on every device, box included (owner decision of 2026-12-15: Google refuses
 * `drive.appdata` to the device authorization grant, SPEC « Google (Synchro) »). Play services keeps the
 * grant; Replaybox keeps the access token in memory with its expiry and asks Play services again, silently
 * and pinned to the signed-in account, when it is about to expire or Drive refuses it. Tokens are never
 * logged: failures carry short English messages without them.
 *
 * The constructor reads [store] once for the initial [state] (Keystore + encrypted prefs): first use off
 * the main thread. An unreadable store (lost Keystore key) counts as signed out.
 */
class GoogleAccount(
    private val store: GoogleTokenStore,
    private val picker: AccountPicker?,
    private val http: OkHttpClient = defaultGoogleHttpClient(),
    private val scope: String = GoogleOAuthApi.SCOPE_DRIVE_APPDATA,
    /** Monotonic milliseconds: token expiries. */
    private val now: () -> Long = ::monotonicMillis,
) : AccessTokens {

    private class CachedToken(val token: AccessToken, val expiresAtMs: Long)

    private val oauth = GoogleOAuthClient(http)
    private val mutex = Mutex()
    private var session: StoredGoogleSession? = runCatching { store.read() }.getOrNull()
    private var cached: CachedToken? = null

    private val mutableState = MutableStateFlow(stateOf(session))
    val state: StateFlow<GoogleAccountState> = mutableState.asStateFlow()

    /** Whether Play services can run the account picker here. False: the UI hides the Synchro. */
    val syncAvailable: Boolean get() = picker?.availability() is GoogleResult.Ok

    /**
     * Step 1: [SignInStep.Done] when an account already consented, else the account picker to launch.
     * [GoogleFailure.PLAY_SERVICES_UNAVAILABLE] when Play services can't run it.
     */
    suspend fun signIn(): GoogleResult<SignInStep> {
        val picker = picker ?: return playServicesMissing()
        picker.availability().let { if (it is GoogleResult.Err) return it }
        val answer = when (val asked = picker.authorize(scope, accountEmail = null)) {
            is GoogleResult.Err -> return asked
            is GoogleResult.Ok -> asked.value
        }
        return when (answer) {
            is PickerAuthorization.Granted -> signedIn(picker, answer).map { SignInStep.Done }
            is PickerAuthorization.NeedsConsent -> GoogleResult.Ok(SignInStep.NeedsConsent(answer.intentSender))
        }
    }

    /** Step 2: the result `Intent` of the picker (null when the user backed out). */
    suspend fun completeSignIn(data: Intent?): GoogleResult<Unit> {
        val picker = picker ?: return playServicesMissing()
        return picker.fromConsentResult(data).andThen { signedIn(picker, it) }
    }

    /**
     * Reads the e-mail from Drive's `about` when the sign-in could not ([signedIn]: Play services gave
     * none and `about` failed, e.g. Drive's API still off). Called after a Sync went through: Drive
     * answers then. Does nothing when signed out, asked to sign in again, or the e-mail is known; a
     * failure keeps the account signed in without one, the next Sync asks again. The e-mail is never
     * logged.
     */
    suspend fun lookUpMissingEmail() {
        val current = mutex.withLock { session }
        if (current == null || current.needsSignIn || current.email != null) return
        val token = when (val asked = accessToken(null)) {
            is GoogleResult.Ok -> asked.value
            is GoogleResult.Err -> return
        }
        val email = aboutEmail(token) ?: return
        saveEmail(current, email)
    }

    /**
     * A valid access token: the cached one until [EXPIRY_MARGIN_MS] before its expiry, else a fresh one
     * from Play services, silently, pinned to the signed-in account. [refusedToken] after a 401: renewed
     * (and dropped from Play services' cache) only if it is still the cached one, so concurrent 401s make
     * one renewal. A withdrawn grant moves [state] to [GoogleAccountState.NeedsSignIn] and answers
     * [GoogleFailure.NEEDS_SIGN_IN].
     */
    override suspend fun accessToken(refusedToken: AccessToken?): GoogleResult<AccessToken> {
        mutex.withLock {
            val current = session ?: return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "token: signed out")
            if (current.needsSignIn) return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "token: sign-in needed")
            val held = cached
            if (held != null && held.token != refusedToken && held.expiresAtMs - EXPIRY_MARGIN_MS > now()) {
                return GoogleResult.Ok(held.token)
            }
            return when (val fresh = pickerToken(stale = refusedToken, accountEmail = current.email)) {
                is GoogleResult.Ok -> {
                    cached = fresh.value
                    GoogleResult.Ok(fresh.value.token)
                }
                is GoogleResult.Err ->
                    if (fresh.failure == GoogleFailure.NEEDS_SIGN_IN) needsSignIn(current, fresh.message) else fresh
            }
        }
    }

    /** Drive refused the grant itself: [state] becomes [GoogleAccountState.NeedsSignIn]. */
    override suspend fun markNeedsSignIn(reason: String) {
        mutex.withLock {
            val current = session ?: return
            if (!current.needsSignIn) needsSignIn(current, reason)
        }
    }

    /**
     * Revokes the grant at Google (POST /revoke with the access token) and forgets it on this device.
     * Local data (Profils, Progression…) is kept. The sign-out always happens; an [GoogleResult.Err] only
     * says the revocation did not reach Google (offline, or Play services could not hand out a token to
     * revoke): the user can still remove Replaybox from their Google account.
     */
    suspend fun signOut(): GoogleResult<Unit> {
        mutex.withLock {
            val current = session
            val revoked: GoogleResult<Unit> = if (current == null) {
                GoogleResult.Ok(Unit)
            } else {
                val token = cached?.token?.let { GoogleResult.Ok(it) }
                    ?: pickerToken(stale = null, accountEmail = current.email).map { it.token }
                token.andThen { t -> oauth.revoke(t.value).also { picker?.clearToken(t.value) } }
            }
            cached = null
            session = null
            persist { store.clear() }
            mutableState.value = GoogleAccountState.SignedOut
            return revoked
        }
    }

    private suspend fun pickerToken(stale: AccessToken?, accountEmail: String?): GoogleResult<CachedToken> {
        val picker = picker ?: return playServicesMissing()
        stale?.let { picker.clearToken(it.value) }
        return picker.authorize(scope, accountEmail).andThen { answer ->
            when (answer) {
                is PickerAuthorization.Granted ->
                    GoogleResult.Ok(CachedToken(AccessToken(answer.accessToken), now() + PICKER_TOKEN_LIFETIME_MS))
                is PickerAuthorization.NeedsConsent ->
                    GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "account picker: consent needed again")
            }
        }
    }

    /**
     * Refuses a grant without [scope] (the user unticked it on the consent screen). Saves the sign-in
     * first, out of reach of cancellation, then reads the e-mail from Drive's `about` when Play services
     * did not give it.
     */
    private suspend fun signedIn(picker: AccountPicker, granted: PickerAuthorization.Granted): GoogleResult<Unit> {
        val grantedScopes = granted.grantedScopes
        if (grantedScopes != null && scope !in grantedScopes) {
            picker.clearToken(granted.accessToken)
            return GoogleResult.Err(GoogleFailure.DENIED, "account picker: drive.appdata not granted")
        }
        val token = AccessToken(granted.accessToken)
        val saved = StoredGoogleSession(granted.accountEmail, needsSignIn = false)
        val stored = withContext(NonCancellable) {
            mutex.withLock {
                if (!persist { store.save(saved) }) return@withLock false
                session = saved
                cached = CachedToken(token, now() + PICKER_TOKEN_LIFETIME_MS)
                mutableState.value = stateOf(saved)
                true
            }
        }
        if (!stored) return GoogleResult.Err(GoogleFailure.SERVICE, "sign-in: token store unavailable")
        if (saved.email != null) return GoogleResult.Ok(Unit)
        aboutEmail(token)?.let { saveEmail(saved, it) }
        return GoogleResult.Ok(Unit)
    }

    /** The account's e-mail from Drive's `about`, null when Drive did not answer or did not say it. */
    private suspend fun aboutEmail(token: AccessToken): String? =
        when (val about = http.send(DriveApi.aboutRequest(token), "about")) {
            is GoogleResult.Ok -> DriveApi.parseAboutEmail(about.value)
            is GoogleResult.Err -> null
        }

    /**
     * Saves [email] into [expected], only if it is still the session: a sign-out, a new sign-in or a
     * withdrawn grant while `about` was asked wins.
     */
    private suspend fun saveEmail(expected: StoredGoogleSession, email: String) {
        mutex.withLock {
            if (session !== expected) return
            val withEmail = expected.copy(email = email)
            persist { store.save(withEmail) }
            session = withEmail
            mutableState.value = stateOf(withEmail)
        }
    }

    /** Called under [mutex]: the grant is gone, keep the e-mail for the « reconnect » prompt. */
    private suspend fun needsSignIn(current: StoredGoogleSession, message: String): GoogleResult.Err {
        val updated = current.copy(needsSignIn = true)
        persist { store.save(updated) }
        session = updated
        cached = null
        mutableState.value = stateOf(updated)
        return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, message)
    }

    private suspend fun persist(write: () -> Unit): Boolean =
        withContext(Dispatchers.IO) { runCatching(write).isSuccess }

    private fun playServicesMissing() =
        GoogleResult.Err(GoogleFailure.PLAY_SERVICES_UNAVAILABLE, "account picker: no Play services")

    private fun stateOf(session: StoredGoogleSession?): GoogleAccountState = when {
        session == null -> GoogleAccountState.SignedOut
        session.needsSignIn -> GoogleAccountState.NeedsSignIn(session.email)
        else -> GoogleAccountState.SignedIn(session.email)
    }

    companion object {
        /** A cached access token is renewed this long before its assumed expiry. */
        const val EXPIRY_MARGIN_MS = 60_000L

        /**
         * Play services does not say when its access token expires (Google's are valid 1 h); it is
         * renewed after this long, and on any 401 (Drive client).
         */
        const val PICKER_TOKEN_LIFETIME_MS = 30 * 60_000L
    }
}

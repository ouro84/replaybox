package com.replaybox.core.google

import android.app.PendingIntent
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sign-in session through the account picker (box and phone): tokens, renewal, sign-out, e-mail.
 * Robolectric only builds the IntentSender of the consent step; HTTP answers come from fixtures.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class GoogleAccountTest {

    private class MemoryStore(var session: StoredGoogleSession? = null) : GoogleTokenStore {
        var broken = false
        override fun read(): StoredGoogleSession? {
            if (broken) throw IllegalStateException("keyset unreadable")
            return session
        }
        override fun save(session: StoredGoogleSession) {
            if (broken) throw IllegalStateException("keyset unreadable")
            this.session = session
        }
        override fun clear() {
            session = null
        }
    }

    private class FakePicker : AccountPicker {
        var available: GoogleResult<Unit> = GoogleResult.Ok(Unit)
        val answers = ArrayDeque<GoogleResult<PickerAuthorization>>()
        val accountsAsked = mutableListOf<String?>()
        var consentAnswer: GoogleResult<PickerAuthorization.Granted> =
            GoogleResult.Ok(PickerAuthorization.Granted("token-2", listOf(SCOPE), EMAIL))
        val cleared = mutableListOf<String>()

        override fun availability() = available
        override suspend fun authorize(scope: String, accountEmail: String?): GoogleResult<PickerAuthorization> {
            accountsAsked += accountEmail
            return answers.removeFirst()
        }
        override fun fromConsentResult(data: Intent?) = consentAnswer
        override suspend fun clearToken(accessToken: String) {
            cleared += accessToken
        }
    }

    private val http = FakeHttp()
    private val store = MemoryStore()
    private val picker = FakePicker()
    private var clock = 1_000_000L

    private fun account(picker: AccountPicker? = this.picker) = GoogleAccount(store, picker, http.client, now = { clock })

    private fun granted(token: String, email: String? = EMAIL, scopes: List<String>? = listOf(SCOPE)) =
        GoogleResult.Ok(PickerAuthorization.Granted(token, scopes, email))

    private fun consent(): PickerAuthorization.NeedsConsent {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pending = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        return PickerAuthorization.NeedsConsent(pending.intentSender)
    }

    private fun failureOf(result: GoogleResult<*>) = (result as GoogleResult.Err).failure

    private suspend fun signedIn(): GoogleAccount {
        val account = account()
        picker.answers += granted("token-1")
        assertThat(account.signIn()).isEqualTo(GoogleResult.Ok(SignInStep.Done))
        return account
    }

    @Test
    fun `starts signed out, a token request needs a sign-in`() = runTest {
        val account = account()

        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(failureOf(account.accessToken())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
        assertThat(picker.accountsAsked).isEmpty()
    }

    @Test
    fun `the Synchro is available only where Play services can run the picker`() = runTest {
        assertThat(account().syncAvailable).isTrue()
        assertThat(account(picker = null).syncAvailable).isFalse()

        picker.available = GoogleResult.Err(GoogleFailure.PLAY_SERVICES_UNAVAILABLE, "Play services: status 1")
        val account = account()
        assertThat(account.syncAvailable).isFalse()
        assertThat(failureOf(account.signIn())).isEqualTo(GoogleFailure.PLAY_SERVICES_UNAVAILABLE)
        assertThat(picker.accountsAsked).isEmpty()
    }

    @Test
    fun `an already consented account signs in at once with the e-mail Play services gives`() = runTest {
        val account = signedIn()

        assertThat(picker.accountsAsked).containsExactly(null)
        assertThat(http.requests).isEmpty()
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(EMAIL))
        assertThat(store.session).isEqualTo(StoredGoogleSession(EMAIL, needsSignIn = false))
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok(AccessToken("token-1")))
        assertThat(picker.accountsAsked).hasSize(1)
    }

    @Test
    fun `without an e-mail from Play services, it is read from Drive about after the sign-in is saved`() = runTest {
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueue(200, "google_drive_about.json")
        var savedBeforeAbout: StoredGoogleSession? = null
        http.onRequest = { savedBeforeAbout = store.session }

        assertThat(account.signIn()).isEqualTo(GoogleResult.Ok(SignInStep.Done))

        val about = http.requests.single()
        assertThat(about.url.encodedPath).isEqualTo("/drive/v3/about")
        assertThat(about.url.queryParameter("fields")).isEqualTo("user(emailAddress)")
        assertThat(about.authorization).isEqualTo("Bearer token-1")
        assertThat(savedBeforeAbout).isEqualTo(StoredGoogleSession(null, needsSignIn = false))
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(EMAIL))
        assertThat(store.session).isEqualTo(StoredGoogleSession(EMAIL, needsSignIn = false))
    }

    @Test
    fun `an unreadable e-mail does not fail the sign-in`() = runTest {
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueue(403, "google_drive_error_insufficient_scopes.json")

        assertThat(account.signIn()).isEqualTo(GoogleResult.Ok(SignInStep.Done))
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(null))
    }

    @Test
    fun `an e-mail Drive could not give at sign-in is read again later`() = runTest {
        // Seen on the box: the first sign-in met Drive's API still off (403 accessNotConfigured),
        // the header said « Compte Google connecté » until a reconnect read `about` again. Not a
        // final answer at sign-in: no Sync went through yet.
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueue(403, "google_drive_error_access_not_configured.json")
        assertThat(account.signIn()).isEqualTo(GoogleResult.Ok(SignInStep.Done))
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(null))

        http.enqueue(200, "google_drive_about.json")
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Found)

        assertThat(http.requests.last().url.encodedPath).isEqualTo("/drive/v3/about")
        assertThat(http.requests.last().authorization).isEqualTo("Bearer token-1")
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(EMAIL))
        assertThat(store.session).isEqualTo(StoredGoogleSession(EMAIL, needsSignIn = false))
        // Known now: no more `about`.
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Skipped)
        assertThat(http.requests).hasSize(2)
        // Renewals are pinned to it.
        clock += GoogleAccount.PICKER_TOKEN_LIFETIME_MS
        picker.answers += granted("token-2", email = null)
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok(AccessToken("token-2")))
        assertThat(picker.accountsAsked.last()).isEqualTo(EMAIL)
    }

    @Test
    fun `looking up a missing e-mail asks nothing when signed out or asked to sign in again`() = runTest {
        val account = account()
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Skipped)

        store.session = StoredGoogleSession(null, needsSignIn = true)
        assertThat(account().lookUpMissingEmail()).isEqualTo(EmailLookup.Skipped)

        assertThat(http.requests).isEmpty()
        assertThat(picker.accountsAsked).isEmpty()
    }

    @Test
    fun `a failed e-mail lookup keeps the account signed in without one`() = runTest {
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueueOffline()
        account.signIn()

        http.enqueue(403, "google_drive_error_insufficient_scopes.json")
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Http(403, GoogleFailure.NEEDS_SIGN_IN))

        assertThat(http.requests).hasSize(2)
        assertThat(http.requests.last().url.encodedPath).isEqualTo("/drive/v3/about")
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(null))
        assertThat(store.session).isEqualTo(StoredGoogleSession(null, needsSignIn = false))
    }

    @Test
    fun `a final answer stops the e-mail lookups until the next sign-in`() = runTest {
        // After a Sync went through, a 403 or a 2xx without an e-mail is about `about` itself.
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueueOffline()
        account.signIn()

        http.enqueue(403, "google_drive_error_insufficient_scopes.json")
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Http(403, GoogleFailure.NEEDS_SIGN_IN))
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Skipped)
        assertThat(http.requests).hasSize(2)

        picker.answers += granted("token-2", email = null)
        http.enqueueOffline()
        account.signIn()
        http.enqueueBody(200, "{\"user\":{}}")
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.NoEmail)
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Skipped)
        assertThat(http.requests).hasSize(4)
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(null))
    }

    @Test
    fun `offline, a refused token, a busy or rate-limited Drive keep the e-mail lookups going`() = runTest {
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueueOffline()
        account.signIn()

        http.enqueueOffline()
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Offline)
        http.enqueue(401, "google_drive_error_auth.json")
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Http(401, GoogleFailure.NEEDS_SIGN_IN))
        http.enqueue(503)
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Http(503, GoogleFailure.RETRY_LATER))
        http.enqueue(429, "google_drive_error_rate_limit.json")
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Http(429, GoogleFailure.RETRY_LATER))
        http.enqueue(403, "google_drive_error_rate_limit.json")
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Http(403, GoogleFailure.RETRY_LATER))
        http.enqueue(200, "google_drive_about.json")
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Found)

        assertThat(http.requests).hasSize(7)
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(EMAIL))
    }

    @Test
    fun `an e-mail lookup without a token says why and asks Drive nothing`() = runTest {
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueueOffline()
        account.signIn()
        clock += GoogleAccount.PICKER_TOKEN_LIFETIME_MS
        picker.answers += GoogleResult.Err(GoogleFailure.OFFLINE, "account picker: offline")

        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.NoToken(GoogleFailure.OFFLINE))
        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `a new sign-in while Drive answers the lookup wins`() = runTest {
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueueOffline()
        account.signIn()

        picker.answers += granted("token-2", email = OTHER_EMAIL)
        http.enqueue(200, "google_drive_about.json")
        http.onRequest = {
            http.onRequest = null
            runBlocking { account.signIn() }
        }
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Superseded)

        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(OTHER_EMAIL))
        assertThat(store.session).isEqualTo(StoredGoogleSession(OTHER_EMAIL, needsSignIn = false))
    }

    @Test
    fun `a sign-out while Drive answers the lookup wins`() = runTest {
        val account = account()
        picker.answers += granted("token-1", email = null)
        http.enqueueOffline()
        account.signIn()

        // The revocation is asked from inside the `about` call: it takes the first answer.
        http.enqueue(200)
        http.enqueue(200, "google_drive_about.json")
        http.onRequest = {
            http.onRequest = null
            runBlocking { account.signOut() }
        }
        assertThat(account.lookUpMissingEmail()).isEqualTo(EmailLookup.Superseded)

        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(store.session).isNull()
    }

    @Test
    fun `each saved sign-in counts, before the state shows it`() = runTest {
        val account = account()
        assertThat(account.signInCount).isEqualTo(0L)
        var countWhenSignedIn = -1L
        val watcher = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            account.state.collect { if (it is GoogleAccountState.SignedIn) countWhenSignedIn = account.signInCount }
        }

        picker.answers += granted("token-1")
        account.signIn()
        assertThat(countWhenSignedIn).isEqualTo(1L)
        picker.answers += granted("token-2")
        account.signIn()
        assertThat(account.signInCount).isEqualTo(2L)
        watcher.cancel()
    }

    @Test
    fun `sign-in goes through the consent screen`() = runTest {
        val account = account()
        val consent = consent()
        picker.answers += GoogleResult.Ok(consent)

        val step = (account.signIn() as GoogleResult.Ok).value
        assertThat(step).isEqualTo(SignInStep.NeedsConsent(consent.intentSender))
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)

        assertThat(account.completeSignIn(Intent())).isEqualTo(GoogleResult.Ok(Unit))
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok(AccessToken("token-2")))
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(EMAIL))
    }

    @Test
    fun `consent refused leaves the account signed out`() = runTest {
        val account = account()
        picker.consentAnswer = GoogleResult.Err(GoogleFailure.DENIED, "account picker: cancelled")

        assertThat(failureOf(account.completeSignIn(null))).isEqualTo(GoogleFailure.DENIED)
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
    }

    @Test
    fun `a grant without drive appdata is refused`() = runTest {
        val account = account()
        picker.answers += granted("token-1", scopes = listOf("openid"))

        assertThat(failureOf(account.signIn())).isEqualTo(GoogleFailure.DENIED)
        assertThat(picker.cleared).containsExactly("token-1")
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(store.session).isNull()
    }

    @Test
    fun `a store that can't be written fails the sign-in`() = runTest {
        val account = account()
        store.broken = true
        picker.answers += granted("token-1")

        assertThat(failureOf(account.signIn())).isEqualTo(GoogleFailure.SERVICE)
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
    }

    @Test
    fun `the token is renewed silently, pinned to the signed-in account, once it is about to expire`() = runTest {
        val account = signedIn()

        clock += GoogleAccount.PICKER_TOKEN_LIFETIME_MS - GoogleAccount.EXPIRY_MARGIN_MS - 1
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok(AccessToken("token-1")))
        clock += 2
        picker.answers += granted("token-2")
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok(AccessToken("token-2")))
        assertThat(picker.accountsAsked).containsExactly(null, EMAIL).inOrder()
        assertThat(picker.cleared).isEmpty()
    }

    @Test
    fun `a refused token is cleared and renewed once, a second caller with it gets the new one`() = runTest {
        val account = signedIn()
        picker.answers += granted("token-2")

        assertThat(account.accessToken(AccessToken("token-1"))).isEqualTo(GoogleResult.Ok(AccessToken("token-2")))
        assertThat(account.accessToken(AccessToken("token-1"))).isEqualTo(GoogleResult.Ok(AccessToken("token-2")))

        assertThat(picker.cleared).containsExactly("token-1")
        assertThat(picker.accountsAsked).hasSize(2)
    }

    @Test
    fun `a withdrawn grant asks for a new sign-in and stops asking Play services`() = runTest {
        val account = signedIn()
        picker.answers += GoogleResult.Ok(consent())

        assertThat(failureOf(account.accessToken(AccessToken("token-1")))).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)

        assertThat(account.state.value).isEqualTo(GoogleAccountState.NeedsSignIn(EMAIL))
        assertThat(store.session).isEqualTo(StoredGoogleSession(EMAIL, needsSignIn = true))
        assertThat(failureOf(account.accessToken())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
        assertThat(picker.accountsAsked).hasSize(2)
    }

    @Test
    fun `a renewal while offline keeps the session`() = runTest {
        val account = signedIn()
        picker.answers += GoogleResult.Err(GoogleFailure.OFFLINE, "account picker: network failure")

        assertThat(failureOf(account.accessToken(AccessToken("token-1")))).isEqualTo(GoogleFailure.OFFLINE)
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(EMAIL))
    }

    @Test
    fun `Drive refusing the grant moves the state to NeedsSignIn`() = runTest {
        val account = signedIn()

        account.markNeedsSignIn("files.list: HTTP 403")

        assertThat(account.state.value).isEqualTo(GoogleAccountState.NeedsSignIn(EMAIL))
        assertThat(store.session).isEqualTo(StoredGoogleSession(EMAIL, needsSignIn = true))
        assertThat(failureOf(account.accessToken())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
    }

    @Test
    fun `a new sign-in clears NeedsSignIn`() = runTest {
        store.session = StoredGoogleSession(EMAIL, needsSignIn = true)
        val account = account()
        picker.answers += granted("token-3")

        account.signIn()

        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(EMAIL))
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok(AccessToken("token-3")))
    }

    @Test
    fun `a stored session is restored at start, an unreadable store counts as signed out`() {
        store.session = StoredGoogleSession(EMAIL, needsSignIn = false)
        assertThat(account().state.value).isEqualTo(GoogleAccountState.SignedIn(EMAIL))

        store.broken = true
        assertThat(account().state.value).isEqualTo(GoogleAccountState.SignedOut)
    }

    @Test
    fun `sign-out revokes the access token, clears the Play services cache and forgets the session`() = runTest {
        val account = signedIn()
        http.enqueueBody(200, "")

        assertThat(account.signOut()).isEqualTo(GoogleResult.Ok(Unit))

        val revoke = http.requests.single()
        assertThat(revoke.url.toString()).isEqualTo("https://oauth2.googleapis.com/revoke")
        assertThat(formFields(revoke.body)).containsExactly("token", "token-1")
        assertThat(picker.cleared).containsExactly("token-1")
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(store.session).isNull()
        assertThat(failureOf(account.accessToken())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
    }

    @Test
    fun `sign-out asks Play services for a token to revoke when none is cached`() = runTest {
        store.session = StoredGoogleSession(EMAIL, needsSignIn = false)
        val account = account()
        picker.answers += granted("token-4")
        http.enqueueBody(200, "")

        assertThat(account.signOut()).isEqualTo(GoogleResult.Ok(Unit))
        assertThat(picker.accountsAsked).containsExactly(EMAIL)
        assertThat(formFields(http.requests.single().body)).containsExactly("token", "token-4")
    }

    @Test
    fun `sign-out without a token to revoke reports it and still signs out`() = runTest {
        store.session = StoredGoogleSession(EMAIL, needsSignIn = false)
        val account = account()
        picker.answers += GoogleResult.Err(GoogleFailure.OFFLINE, "account picker: network failure")

        assertThat(failureOf(account.signOut())).isEqualTo(GoogleFailure.OFFLINE)
        assertThat(http.requests).isEmpty()
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(store.session).isNull()
    }

    @Test
    fun `sign-out while offline still signs out locally and reports the failed revocation`() = runTest {
        val account = signedIn()
        http.enqueueOffline()

        assertThat(failureOf(account.signOut())).isEqualTo(GoogleFailure.OFFLINE)
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(store.session).isNull()
    }

    private companion object {
        const val SCOPE = GoogleOAuthApi.SCOPE_DRIVE_APPDATA
        const val EMAIL = "foyer@example.com"
        const val OTHER_EMAIL = "autre@example.com"
    }
}

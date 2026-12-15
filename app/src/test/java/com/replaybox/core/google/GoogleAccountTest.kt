package com.replaybox.core.google

import android.app.PendingIntent
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sign-in session: tokens, refresh, sign-out, account e-mail. Robolectric only builds the
 * IntentSender of the phone consent step; every HTTP answer comes from fixtures.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class GoogleAccountTest {

    private class MemoryStore(var session: StoredGoogleSession? = null) : GoogleTokenStore {
        override fun read() = session
        override fun save(session: StoredGoogleSession) {
            this.session = session
        }
        override fun clear() {
            session = null
        }
    }

    private class FakePhone : PhoneAuthorizer {
        val answers = ArrayDeque<GoogleResult<PhoneAuthorization>>()
        var consentAnswer: GoogleResult<PhoneAuthorization.Granted> = GoogleResult.Ok(PhoneAuthorization.Granted("phone-token-2"))
        val cleared = mutableListOf<String>()
        var authorizeCalls = 0

        override suspend fun authorize(scope: String): GoogleResult<PhoneAuthorization> {
            authorizeCalls++
            return answers.removeFirst()
        }
        override fun fromConsentResult(data: Intent?) = consentAnswer
        override suspend fun clearToken(accessToken: String) {
            cleared += accessToken
        }
    }

    private val http = FakeHttp()
    private val store = MemoryStore()
    private val phone = FakePhone()
    private var clock = 1_000_000L
    private val configured = GoogleOAuthConfig(tvClientId = "tv-client", tvClientSecret = "tv-secret")

    private fun account(config: GoogleOAuthConfig = configured) =
        GoogleAccount(config, store, phone, http.client, now = { clock })

    private fun consent(): PhoneAuthorization.NeedsConsent {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pending = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        return PhoneAuthorization.NeedsConsent(pending.intentSender)
    }

    private fun failureOf(result: GoogleResult<*>) = (result as GoogleResult.Err).failure

    private suspend fun signInWithDeviceCode(account: GoogleAccount) {
        http.enqueue(200, "google_device_code.json")
        http.enqueue(200, "google_token_device_granted.json")
        http.enqueue(200, "google_drive_about.json")
        val code = (account.startDeviceSignIn() as GoogleResult.Ok).value
        assertThat(account.completeDeviceSignIn(code)).isEqualTo(GoogleResult.Ok(Unit))
    }

    @Test
    fun `starts signed out, a token request needs a sign-in`() = runTest {
        val account = account()

        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(failureOf(account.accessToken())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
        assertThat(http.requests).isEmpty()
    }

    @Test
    fun `without the TV client the Synchro is unavailable and the device flow never calls Google`() = runTest {
        val account = account(GoogleOAuthConfig(tvClientId = "", tvClientSecret = ""))

        assertThat(account.syncAvailable).isFalse()
        assertThat(failureOf(account.startDeviceSignIn())).isEqualTo(GoogleFailure.SERVICE)
        assertThat(http.requests).isEmpty()
        assertThat(account(configured).syncAvailable).isTrue()
    }

    @Test
    fun `device sign-in stores the refresh token, caches the access token and reads the e-mail`() = runTest {
        val account = account()

        signInWithDeviceCode(account)

        assertThat(formFields(http.requests[0].body)["scope"]).isEqualTo(GoogleOAuthApi.SCOPE_DRIVE_APPDATA)
        val about = http.requests[2]
        assertThat(about.url.encodedPath).isEqualTo("/drive/v3/about")
        assertThat(about.url.queryParameter("fields")).isEqualTo("user(emailAddress)")
        assertThat(about.authorization).isEqualTo("Bearer FAKE-access-token-1")
        assertThat(account.state.value)
            .isEqualTo(GoogleAccountState.SignedIn("foyer@example.com", GoogleSignInMethod.DEVICE_CODE))
        assertThat(store.session).isEqualTo(
            StoredGoogleSession(GoogleSignInMethod.DEVICE_CODE, "FAKE-refresh-token", "foyer@example.com", needsSignIn = false),
        )
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok("FAKE-access-token-1"))
        assertThat(http.requests).hasSize(3)
    }

    @Test
    fun `an unreadable e-mail does not fail the sign-in`() = runTest {
        val account = account()
        http.enqueue(200, "google_device_code.json")
        http.enqueue(200, "google_token_device_granted.json")
        http.enqueue(403, "google_drive_error_insufficient_scopes.json")

        val code = (account.startDeviceSignIn() as GoogleResult.Ok).value
        assertThat(account.completeDeviceSignIn(code)).isEqualTo(GoogleResult.Ok(Unit))

        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedIn(null, GoogleSignInMethod.DEVICE_CODE))
    }

    @Test
    fun `a refused device sign-in leaves the account signed out`() = runTest {
        val account = account()
        http.enqueue(200, "google_device_code.json")
        http.enqueue(403, "google_token_access_denied.json")

        val code = (account.startDeviceSignIn() as GoogleResult.Ok).value
        assertThat(failureOf(account.completeDeviceSignIn(code))).isEqualTo(GoogleFailure.DENIED)

        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(store.session).isNull()
    }

    @Test
    fun `the access token is refreshed on demand once it is about to expire`() = runTest {
        val account = account()
        signInWithDeviceCode(account)

        clock += 3_599_000L - 61_000L
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok("FAKE-access-token-1"))
        clock += 2_000L
        http.enqueue(200, "google_token_refreshed.json")
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok("FAKE-access-token-2"))
        assertThat(formFields(http.requests.last().body)["refresh_token"]).isEqualTo("FAKE-refresh-token")
    }

    @Test
    fun `a forced refresh skips the cached token`() = runTest {
        val account = account()
        signInWithDeviceCode(account)
        http.enqueue(200, "google_token_refreshed.json")

        assertThat(account.accessToken(forceRefresh = true)).isEqualTo(GoogleResult.Ok("FAKE-access-token-2"))
    }

    @Test
    fun `a revoked grant drops the refresh token and asks for a new sign-in`() = runTest {
        val account = account()
        signInWithDeviceCode(account)
        http.enqueue(400, "google_token_invalid_grant.json")

        assertThat(failureOf(account.accessToken(forceRefresh = true))).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)

        assertThat(account.state.value)
            .isEqualTo(GoogleAccountState.NeedsSignIn("foyer@example.com", GoogleSignInMethod.DEVICE_CODE))
        assertThat(store.session).isEqualTo(
            StoredGoogleSession(GoogleSignInMethod.DEVICE_CODE, null, "foyer@example.com", needsSignIn = true),
        )
        val calls = http.requests.size
        assertThat(failureOf(account.accessToken())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
        assertThat(http.requests).hasSize(calls)
    }

    @Test
    fun `a refresh while offline keeps the session`() = runTest {
        val account = account()
        signInWithDeviceCode(account)
        http.enqueueOffline()

        assertThat(failureOf(account.accessToken(forceRefresh = true))).isEqualTo(GoogleFailure.OFFLINE)
        assertThat(account.state.value).isInstanceOf(GoogleAccountState.SignedIn::class.java)
    }

    @Test
    fun `a stored session is restored at start`() {
        store.session = StoredGoogleSession(GoogleSignInMethod.DEVICE_CODE, "r", "foyer@example.com", needsSignIn = false)

        assertThat(account().state.value)
            .isEqualTo(GoogleAccountState.SignedIn("foyer@example.com", GoogleSignInMethod.DEVICE_CODE))
    }

    @Test
    fun `device sign-out revokes the refresh token and forgets the session`() = runTest {
        val account = account()
        signInWithDeviceCode(account)
        http.enqueueBody(200, "")

        assertThat(account.signOut()).isEqualTo(GoogleResult.Ok(Unit))

        assertThat(formFields(http.requests.last().body)).containsExactly("token", "FAKE-refresh-token")
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(store.session).isNull()
        assertThat(failureOf(account.accessToken())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
    }

    @Test
    fun `sign-out while offline still signs out locally and reports the failed revocation`() = runTest {
        val account = account()
        signInWithDeviceCode(account)
        http.enqueueOffline()

        assertThat(failureOf(account.signOut())).isEqualTo(GoogleFailure.OFFLINE)
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
        assertThat(store.session).isNull()
    }

    @Test
    fun `phone sign-in already granted is done at once`() = runTest {
        val account = account()
        phone.answers += GoogleResult.Ok(PhoneAuthorization.Granted("phone-token-1"))
        http.enqueue(200, "google_drive_about.json")

        assertThat(account.phoneSignIn()).isEqualTo(GoogleResult.Ok(PhoneSignInStep.Done))

        assertThat(http.requests.single().authorization).isEqualTo("Bearer phone-token-1")
        assertThat(account.state.value)
            .isEqualTo(GoogleAccountState.SignedIn("foyer@example.com", GoogleSignInMethod.ACCOUNT_PICKER))
        assertThat(store.session)
            .isEqualTo(StoredGoogleSession(GoogleSignInMethod.ACCOUNT_PICKER, null, "foyer@example.com", needsSignIn = false))
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok("phone-token-1"))
    }

    @Test
    fun `phone sign-in goes through the consent screen`() = runTest {
        val account = account()
        val consent = consent()
        phone.answers += GoogleResult.Ok(consent)

        val step = (account.phoneSignIn() as GoogleResult.Ok).value
        assertThat(step).isEqualTo(PhoneSignInStep.NeedsConsent(consent.intentSender))
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)

        http.enqueue(200, "google_drive_about.json")
        assertThat(account.completePhoneSignIn(Intent())).isEqualTo(GoogleResult.Ok(Unit))
        assertThat(account.accessToken()).isEqualTo(GoogleResult.Ok("phone-token-2"))
        assertThat(account.state.value).isInstanceOf(GoogleAccountState.SignedIn::class.java)
    }

    @Test
    fun `phone consent refused leaves the account signed out`() = runTest {
        val account = account()
        phone.consentAnswer = GoogleResult.Err(GoogleFailure.DENIED, "consent cancelled")

        assertThat(failureOf(account.completePhoneSignIn(null))).isEqualTo(GoogleFailure.DENIED)
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
    }

    @Test
    fun `phone forced refresh clears the cached token before asking Play services again`() = runTest {
        val account = account()
        phone.answers += GoogleResult.Ok(PhoneAuthorization.Granted("phone-token-1"))
        http.enqueue(200, "google_drive_about.json")
        account.phoneSignIn()

        phone.answers += GoogleResult.Ok(PhoneAuthorization.Granted("phone-token-3"))
        assertThat(account.accessToken(forceRefresh = true)).isEqualTo(GoogleResult.Ok("phone-token-3"))
        assertThat(phone.cleared).containsExactly("phone-token-1")
    }

    @Test
    fun `phone grant withdrawn asks for a new sign-in`() = runTest {
        val account = account()
        phone.answers += GoogleResult.Ok(PhoneAuthorization.Granted("phone-token-1"))
        http.enqueue(200, "google_drive_about.json")
        account.phoneSignIn()

        phone.answers += GoogleResult.Ok(consent())
        assertThat(failureOf(account.accessToken(forceRefresh = true))).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
        assertThat(account.state.value)
            .isEqualTo(GoogleAccountState.NeedsSignIn("foyer@example.com", GoogleSignInMethod.ACCOUNT_PICKER))
    }

    @Test
    fun `phone sign-out revokes the access token and clears the Play services cache`() = runTest {
        val account = account()
        phone.answers += GoogleResult.Ok(PhoneAuthorization.Granted("phone-token-1"))
        http.enqueue(200, "google_drive_about.json")
        account.phoneSignIn()
        http.enqueueBody(200, "")

        assertThat(account.signOut()).isEqualTo(GoogleResult.Ok(Unit))

        assertThat(formFields(http.requests.last().body)).containsExactly("token", "phone-token-1")
        assertThat(phone.cleared).containsExactly("phone-token-1")
        assertThat(account.state.value).isEqualTo(GoogleAccountState.SignedOut)
    }
}

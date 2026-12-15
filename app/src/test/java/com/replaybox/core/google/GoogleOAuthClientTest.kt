package com.replaybox.core.google

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Token revocation at sign-out (SPEC « Google (Synchro) »): Google's documented shape, not yet measured. */
@OptIn(ExperimentalCoroutinesApi::class)
class GoogleOAuthClientTest {

    private val http = FakeHttp()
    private val oauth = GoogleOAuthClient(http.client)

    @Test
    fun `revoke posts the token as a form field`() = runTest {
        http.enqueueBody(200, "")

        val result = oauth.revoke("FAKE-access-token")

        val sent = http.requests.single()
        assertThat(sent.method).isEqualTo("POST")
        assertThat(sent.url.toString()).isEqualTo("https://oauth2.googleapis.com/revoke")
        assertThat(sent.contentType).startsWith("application/x-www-form-urlencoded")
        assertThat(formFields(sent.body)).containsExactly("token", "FAKE-access-token")
        assertThat(result).isEqualTo(GoogleResult.Ok(Unit))
    }

    @Test
    fun `revoke of an already invalid token is not an error`() = runTest {
        http.enqueueBody(400, """{"error":"invalid_token","error_description":"Token expired or revoked"}""")

        assertThat(oauth.revoke("gone")).isEqualTo(GoogleResult.Ok(Unit))
    }

    @Test
    fun `revoke offline or on a 5xx reports it`() = runTest {
        http.enqueueOffline()
        http.enqueueBody(503, "")

        assertThat((oauth.revoke("t") as GoogleResult.Err).failure).isEqualTo(GoogleFailure.OFFLINE)
        assertThat((oauth.revoke("t") as GoogleResult.Err).failure).isEqualTo(GoogleFailure.RETRY_LATER)
    }

    @Test
    fun `secrets never show in toString`() {
        assertThat(AccessToken("FAKE-access-token").toString()).doesNotContain("FAKE")
        assertThat(HttpAnswer(200, """{"access_token":"FAKE"}""").toString()).doesNotContain("FAKE")
        assertThat(DriveContent(DriveFile("id", 1, null), "private sync data").toString()).doesNotContain("private")
        assertThat(GoogleAccountState.SignedIn("foyer@example.com").toString()).doesNotContain("foyer")
        assertThat(GoogleAccountState.NeedsSignIn("foyer@example.com").toString()).doesNotContain("foyer")
        assertThat(StoredGoogleSession("foyer@example.com", false).toString()).doesNotContain("foyer")
        assertThat(PickerAuthorization.Granted("FAKE-access-token", null, "foyer@example.com").toString())
            .doesNotContain("FAKE")
    }
}

package com.replaybox.core.google

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Device authorization grant and token endpoint (SPEC « Google (Synchro) »). The device code
 * answers are measured (2026-12-15); the token answers follow Google's documented shapes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GoogleOAuthClientTest {

    private val http = FakeHttp()
    private val oauth = GoogleOAuthClient(http.client, clientId = "tv-client", clientSecret = "tv-secret")

    private fun deviceCode(expiresIn: Int = 1800, interval: Int = 5) =
        DeviceCode("dc", "QWE-RTY-UIOP", "https://www.google.com/device", expiresIn, interval)

    @Test
    fun `device code request posts the client id and the scope`() = runTest {
        http.enqueue(200, "google_device_code.json")

        val result = oauth.requestDeviceCode(GoogleOAuthApi.SCOPE_DRIVE_APPDATA)

        val sent = http.requests.single()
        assertThat(sent.method).isEqualTo("POST")
        assertThat(sent.url.toString()).isEqualTo("https://oauth2.googleapis.com/device/code")
        assertThat(sent.contentType).startsWith("application/x-www-form-urlencoded")
        assertThat(formFields(sent.body)).containsExactly(
            "client_id", "tv-client",
            "scope", "https://www.googleapis.com/auth/drive.appdata",
        )
        assertThat(result).isEqualTo(
            GoogleResult.Ok(DeviceCode("FAKE-scrubbed-device-code", "QWE-RTY-UIOP", "https://www.google.com/device", 1800, 5)),
        )
    }

    @Test
    fun `device code refused scope maps to SCOPE_REJECTED`() = runTest {
        http.enqueue(400, "google_device_code_invalid_scope.json")

        val result = oauth.requestDeviceCode(GoogleOAuthApi.SCOPE_DRIVE_APPDATA)

        assertThat((result as GoogleResult.Err).failure).isEqualTo(GoogleFailure.SCOPE_REJECTED)
    }

    @Test
    fun `device code offline maps to OFFLINE`() = runTest {
        http.enqueueOffline()

        val result = oauth.requestDeviceCode(GoogleOAuthApi.SCOPE_DRIVE_APPDATA)

        assertThat((result as GoogleResult.Err).failure).isEqualTo(GoogleFailure.OFFLINE)
    }

    @Test
    fun `polling waits the interval, retries while pending, and returns the grant`() = runTest {
        http.enqueue(428, "google_token_authorization_pending.json")
        http.enqueue(428, "google_token_authorization_pending.json")
        http.enqueue(200, "google_token_device_granted.json")

        val result = oauth.awaitDeviceToken(deviceCode())

        val grant = (result as GoogleResult.Ok).value
        assertThat(grant.accessToken).isEqualTo("FAKE-access-token-1")
        assertThat(grant.refreshToken).isEqualTo("FAKE-refresh-token")
        assertThat(grant.expiresInSeconds).isEqualTo(3599)
        assertThat(currentTime).isEqualTo(15_000)
        assertThat(http.requests).hasSize(3)
        val poll = http.requests.first()
        assertThat(poll.url.toString()).isEqualTo("https://oauth2.googleapis.com/token")
        assertThat(formFields(poll.body)).containsExactly(
            "client_id", "tv-client",
            "client_secret", "tv-secret",
            "device_code", "dc",
            "grant_type", "urn:ietf:params:oauth:grant-type:device_code",
        )
    }

    @Test
    fun `slow_down adds 5 seconds to every later poll`() = runTest {
        http.enqueue(403, "google_token_slow_down.json")   // t = 5 s
        http.enqueue(428, "google_token_authorization_pending.json") // t = 15 s
        http.enqueue(403, "google_token_slow_down.json")   // t = 25 s
        http.enqueue(200, "google_token_device_granted.json") // t = 40 s

        val result = oauth.awaitDeviceToken(deviceCode())

        assertThat(result).isInstanceOf(GoogleResult.Ok::class.java)
        assertThat(currentTime).isEqualTo(40_000)
    }

    @Test
    fun `access_denied stops with DENIED`() = runTest {
        http.enqueue(428, "google_token_authorization_pending.json")
        http.enqueue(403, "google_token_access_denied.json")

        val result = oauth.awaitDeviceToken(deviceCode())

        assertThat((result as GoogleResult.Err).failure).isEqualTo(GoogleFailure.DENIED)
        assertThat(http.pending).isEqualTo(0)
    }

    @Test
    fun `expired_token stops with EXPIRED`() = runTest {
        http.enqueue(400, "google_token_expired_token.json")

        val result = oauth.awaitDeviceToken(deviceCode())

        assertThat((result as GoogleResult.Err).failure).isEqualTo(GoogleFailure.EXPIRED)
    }

    @Test
    fun `invalid_grant while polling means the device code is no longer valid`() = runTest {
        http.enqueue(400, "google_token_invalid_grant.json")

        val result = oauth.awaitDeviceToken(deviceCode())

        assertThat((result as GoogleResult.Err).failure).isEqualTo(GoogleFailure.EXPIRED)
    }

    @Test
    fun `the code expires on its own deadline without another poll`() = runTest {
        repeat(3) { http.enqueue(428, "google_token_authorization_pending.json") }

        val result = oauth.awaitDeviceToken(deviceCode(expiresIn = 15, interval = 5))

        assertThat((result as GoogleResult.Err).failure).isEqualTo(GoogleFailure.EXPIRED)
        assertThat(http.requests).hasSize(3)
        assertThat(currentTime).isEqualTo(15_000)
    }

    @Test
    fun `a network blip or a 5xx keeps polling, three blips in a row stop with OFFLINE`() = runTest {
        http.enqueueOffline()
        http.enqueue(503)
        http.enqueue(200, "google_token_device_granted.json")
        assertThat(oauth.awaitDeviceToken(deviceCode())).isInstanceOf(GoogleResult.Ok::class.java)

        repeat(3) { http.enqueueOffline() }
        val offline = oauth.awaitDeviceToken(deviceCode())
        assertThat((offline as GoogleResult.Err).failure).isEqualTo(GoogleFailure.OFFLINE)
    }

    @Test
    fun `invalid_client while polling is a SERVICE failure`() = runTest {
        http.enqueue(401, "google_token_invalid_client.json")

        val result = oauth.awaitDeviceToken(deviceCode())

        assertThat((result as GoogleResult.Err).failure).isEqualTo(GoogleFailure.SERVICE)
    }

    @Test
    fun `refresh posts the refresh token and parses the new access token`() = runTest {
        http.enqueue(200, "google_token_refreshed.json")

        val result = oauth.refresh("FAKE-refresh-token")

        assertThat(formFields(http.requests.single().body)).containsExactly(
            "client_id", "tv-client",
            "client_secret", "tv-secret",
            "refresh_token", "FAKE-refresh-token",
            "grant_type", "refresh_token",
        )
        val grant = (result as GoogleResult.Ok).value
        assertThat(grant.accessToken).isEqualTo("FAKE-access-token-2")
        assertThat(grant.refreshToken).isNull()
    }

    @Test
    fun `refresh invalid_grant needs a new sign-in, 5xx retries later`() = runTest {
        http.enqueue(400, "google_token_invalid_grant.json")
        http.enqueue(500)

        assertThat((oauth.refresh("r") as GoogleResult.Err).failure).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
        assertThat((oauth.refresh("r") as GoogleResult.Err).failure).isEqualTo(GoogleFailure.RETRY_LATER)
    }

    @Test
    fun `revoke posts the token as a form field`() = runTest {
        http.enqueueBody(200, "")

        val result = oauth.revoke("FAKE-refresh-token")

        val sent = http.requests.single()
        assertThat(sent.url.toString()).isEqualTo("https://oauth2.googleapis.com/revoke")
        assertThat(formFields(sent.body)).containsExactly("token", "FAKE-refresh-token")
        assertThat(result).isEqualTo(GoogleResult.Ok(Unit))
    }

    @Test
    fun `revoke of an already invalid token is not an error`() = runTest {
        http.enqueueBody(400, """{"error":"invalid_token","error_description":"Token expired or revoked"}""")

        assertThat(oauth.revoke("gone")).isEqualTo(GoogleResult.Ok(Unit))
    }

    @Test
    fun `tokens and codes never show in toString`() {
        val grant = TokenGrant("FAKE-access-token-1", 3599, "FAKE-refresh-token", null)
        val code = deviceCode()
        assertThat(grant.toString()).doesNotContain("FAKE")
        assertThat(code.toString()).doesNotContain("dc,")
        assertThat(code.toString()).doesNotContain("QWE")
    }
}

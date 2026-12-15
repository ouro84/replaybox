package com.replaybox.core.google

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Google OAuth 2.0 endpoints the Synchro still calls itself (SPEC « Google (Synchro) »). Sign-in goes
 * through the Play services account picker on every device; the device authorization grant was dropped
 * because Google refuses `drive.appdata` there (measured 2026-12-15,
 * `fixtures/google_device_code_invalid_scope.json`).
 */
object GoogleOAuthApi {
    /** The only scope of the Synchro (ADR 0003): the hidden `appDataFolder` of the user's Drive. */
    const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"

    const val REVOKE_URL = "https://oauth2.googleapis.com/revoke"

    /** Revokes the grant: an access token revokes the whole grant of Replaybox for that account. */
    fun revokeRequest(token: String): Request =
        Request.Builder().url(REVOKE_URL).post(FormBody.Builder().add("token", token).build()).build()
}

/** Token revocation (sign-out). Documented by Google, not yet measured. */
class GoogleOAuthClient(private val http: OkHttpClient) {

    /**
     * Revokes [token]. Google answers 200 on success and 400 for a token already invalid: both mean
     * the grant is gone. Offline or 5xx: [GoogleResult.Err], the grant may still live at Google.
     */
    suspend fun revoke(token: String): GoogleResult<Unit> =
        http.send(GoogleOAuthApi.revokeRequest(token), "revoke").andThen { answer ->
            when {
                answer.isSuccessful || answer.code == 400 -> GoogleResult.Ok(Unit)
                answer.code >= 500 || answer.code == 429 ->
                    GoogleResult.Err(GoogleFailure.RETRY_LATER, "revoke: HTTP ${answer.code}")
                else -> GoogleResult.Err(GoogleFailure.SERVICE, "revoke: HTTP ${answer.code}")
            }
        }
}

package com.replaybox.core.google

import kotlinx.coroutines.delay
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A device code to show on the box: the user opens [verificationUrl] on another device and types
 * [userCode] (measured shape `AAA-AAA-AAAA`). Valid [expiresInSeconds] (measured 1800); Replaybox
 * polls every [intervalSeconds] (measured 5). [toString] hides both codes.
 */
data class DeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSeconds: Int,
    val intervalSeconds: Int,
) {
    override fun toString(): String =
        "DeviceCode(url=$verificationUrl, expiresIn=${expiresInSeconds}s, interval=${intervalSeconds}s)"
}

/** Tokens of a token-endpoint answer. [refreshToken] is null on a refresh. [toString] hides the tokens. */
data class TokenGrant(
    val accessToken: String,
    val expiresInSeconds: Long,
    val refreshToken: String?,
    val scope: String?,
) {
    override fun toString(): String =
        "TokenGrant(expiresIn=${expiresInSeconds}s, refreshToken=${if (refreshToken != null) "yes" else "no"}, scope=$scope)"
}

/** One answer of the device-code polling. */
internal sealed class PollOutcome {
    data class Granted(val grant: TokenGrant) : PollOutcome()
    object Pending : PollOutcome()
    object SlowDown : PollOutcome()
    data class Stop(val error: GoogleResult.Err) : PollOutcome()
}

/**
 * Pure request builders and parsers of Google's OAuth 2.0 endpoints (SPEC « Google (Synchro) »).
 * Device code: measured 2026-12-15. Token polling, refresh and revoke: Google's documented shapes,
 * to measure at the first device sign-in.
 */
object GoogleOAuthApi {
    /** The only scope of the Synchro (ADR 0003): the hidden `appDataFolder` of the user's Drive. */
    const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"

    const val DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code"
    const val TOKEN_URL = "https://oauth2.googleapis.com/token"
    const val REVOKE_URL = "https://oauth2.googleapis.com/revoke"
    const val DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"

    /** RFC 8628 §3.5: after `slow_down`, every later poll waits 5 s more. */
    const val SLOW_DOWN_STEP_SECONDS = 5

    fun deviceCodeRequest(clientId: String, scope: String): Request = post(
        DEVICE_CODE_URL,
        FormBody.Builder().add("client_id", clientId).add("scope", scope).build(),
    )

    fun devicePollRequest(clientId: String, clientSecret: String, deviceCode: String): Request = post(
        TOKEN_URL,
        FormBody.Builder()
            .add("client_id", clientId)
            .add("client_secret", clientSecret)
            .add("device_code", deviceCode)
            .add("grant_type", DEVICE_GRANT_TYPE)
            .build(),
    )

    fun refreshRequest(clientId: String, clientSecret: String, refreshToken: String): Request = post(
        TOKEN_URL,
        FormBody.Builder()
            .add("client_id", clientId)
            .add("client_secret", clientSecret)
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .build(),
    )

    /** Revokes the grant: a refresh token, or an access token (which revokes its refresh token too). */
    fun revokeRequest(token: String): Request = post(REVOKE_URL, FormBody.Builder().add("token", token).build())

    internal fun parseDeviceCode(answer: HttpAnswer): GoogleResult<DeviceCode> {
        val root = GoogleJson.parseObject(answer.body)
        if (answer.isSuccessful) {
            val deviceCode = GoogleJson.str(root, "device_code")
            val userCode = GoogleJson.str(root, "user_code")
            // Google names it verification_url; RFC 8628 says verification_uri.
            val url = GoogleJson.str(root, "verification_url") ?: GoogleJson.str(root, "verification_uri")
            val expiresIn = GoogleJson.long(root, "expires_in")?.toInt()
            if (deviceCode.isNullOrEmpty() || userCode.isNullOrEmpty() || url.isNullOrEmpty() || expiresIn == null) {
                return GoogleResult.Err(GoogleFailure.SERVICE, "device code: incomplete answer")
            }
            val interval = GoogleJson.long(root, "interval")?.toInt()?.takeIf { it > 0 } ?: DEFAULT_INTERVAL_SECONDS
            return GoogleResult.Ok(DeviceCode(deviceCode, userCode, url, expiresIn, interval))
        }
        val error = GoogleJson.str(root, "error")
        return when {
            error == "invalid_scope" -> GoogleResult.Err(GoogleFailure.SCOPE_REJECTED, "device code: scope refused (invalid_scope)")
            else -> statusFailure("device code", answer.code, error)
        }
    }

    internal fun parsePoll(answer: HttpAnswer): PollOutcome {
        if (answer.isSuccessful) {
            return when (val grant = parseGrant(answer, "device token")) {
                is GoogleResult.Ok -> PollOutcome.Granted(grant.value)
                is GoogleResult.Err -> PollOutcome.Stop(grant)
            }
        }
        // 5xx and 429: transient, keep polling until the code expires.
        if (answer.code >= 500 || answer.code == 429) return PollOutcome.Pending
        return when (val error = GoogleJson.str(GoogleJson.parseObject(answer.body), "error")) {
            "authorization_pending" -> PollOutcome.Pending
            "slow_down" -> PollOutcome.SlowDown
            "access_denied" -> PollOutcome.Stop(GoogleResult.Err(GoogleFailure.DENIED, "device token: access_denied"))
            // expired_token: RFC 8628; invalid_grant: Google's answer for an unknown or used device code.
            "expired_token", "invalid_grant" ->
                PollOutcome.Stop(GoogleResult.Err(GoogleFailure.EXPIRED, "device token: $error"))
            else -> PollOutcome.Stop(statusFailure("device token", answer.code, error))
        }
    }

    internal fun parseRefresh(answer: HttpAnswer): GoogleResult<TokenGrant> {
        if (answer.isSuccessful) return parseGrant(answer, "refresh")
        val error = GoogleJson.str(GoogleJson.parseObject(answer.body), "error")
        return if (error == "invalid_grant") {
            GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "refresh: invalid_grant (revoked or expired)")
        } else {
            statusFailure("refresh", answer.code, error)
        }
    }

    private fun parseGrant(answer: HttpAnswer, step: String): GoogleResult<TokenGrant> {
        val root = GoogleJson.parseObject(answer.body)
        val access = GoogleJson.str(root, "access_token")
        if (access.isNullOrEmpty()) return GoogleResult.Err(GoogleFailure.SERVICE, "$step: no access_token")
        return GoogleResult.Ok(
            TokenGrant(
                accessToken = access,
                expiresInSeconds = GoogleJson.long(root, "expires_in") ?: DEFAULT_TOKEN_LIFETIME_SECONDS,
                refreshToken = GoogleJson.str(root, "refresh_token")?.takeIf { it.isNotEmpty() },
                scope = GoogleJson.str(root, "scope"),
            ),
        )
    }

    private fun statusFailure(step: String, code: Int, error: String?): GoogleResult.Err {
        val detail = "$step: HTTP $code" + (error?.let { " ($it)" } ?: "")
        val failure = if (code >= 500 || code == 429) GoogleFailure.RETRY_LATER else GoogleFailure.SERVICE
        return GoogleResult.Err(failure, detail)
    }

    private fun post(url: String, body: FormBody): Request = Request.Builder().url(url).post(body).build()

    private const val DEFAULT_INTERVAL_SECONDS = 5
    private const val DEFAULT_TOKEN_LIFETIME_SECONDS = 3600L
}

/**
 * The « TVs and Limited Input devices » client calls: device authorization grant, refresh and
 * revoke. Holds no token: [GoogleAccount] keeps them.
 */
class GoogleOAuthClient(
    private val http: OkHttpClient,
    private val clientId: String,
    private val clientSecret: String,
) {

    suspend fun requestDeviceCode(scope: String): GoogleResult<DeviceCode> =
        http.send(GoogleOAuthApi.deviceCodeRequest(clientId, scope), "device code")
            .andThen(GoogleOAuthApi::parseDeviceCode)

    /**
     * Polls the token endpoint until the user approves [code] on another device (RFC 8628 §3.4-3.5):
     * waits [DeviceCode.intervalSeconds] before each poll, adds 5 s for good after each `slow_down`,
     * stops on `access_denied` ([GoogleFailure.DENIED]), `expired_token` or the code's own deadline
     * ([GoogleFailure.EXPIRED]). Network blips and 5xx keep polling; [MAX_NETWORK_FAILURES] blips in a
     * row stop with [GoogleFailure.OFFLINE]. Cancel the calling coroutine to abort.
     */
    suspend fun awaitDeviceToken(code: DeviceCode): GoogleResult<TokenGrant> {
        var interval = code.intervalSeconds.coerceAtLeast(1)
        var elapsed = 0L
        var networkFailures = 0
        while (true) {
            if (elapsed + interval > code.expiresInSeconds) {
                return GoogleResult.Err(GoogleFailure.EXPIRED, "device token: code expired before approval")
            }
            delay(interval * 1000L)
            elapsed += interval
            val answer = when (val sent = http.send(GoogleOAuthApi.devicePollRequest(clientId, clientSecret, code.deviceCode), "device token")) {
                is GoogleResult.Err -> {
                    if (++networkFailures >= MAX_NETWORK_FAILURES) return sent
                    continue
                }
                is GoogleResult.Ok -> sent.value
            }
            networkFailures = 0
            when (val outcome = GoogleOAuthApi.parsePoll(answer)) {
                PollOutcome.Pending -> Unit
                PollOutcome.SlowDown -> interval += GoogleOAuthApi.SLOW_DOWN_STEP_SECONDS
                is PollOutcome.Granted -> return GoogleResult.Ok(outcome.grant)
                is PollOutcome.Stop -> return outcome.error
            }
        }
    }

    suspend fun refresh(refreshToken: String): GoogleResult<TokenGrant> =
        http.send(GoogleOAuthApi.refreshRequest(clientId, clientSecret, refreshToken), "refresh")
            .andThen(GoogleOAuthApi::parseRefresh)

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

    companion object {
        const val MAX_NETWORK_FAILURES = 3
    }
}

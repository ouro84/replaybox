package com.replaybox.core.google

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume

/** An answer of the system account picker. */
sealed class PickerAuthorization {
    /**
     * Access granted. [grantedScopes] as Play services reports them (null: not reported). [accountEmail]
     * is the chosen account when Play services says it (null otherwise). [toString] hides the token and
     * the e-mail.
     */
    data class Granted(
        val accessToken: String,
        val grantedScopes: List<String>? = null,
        val accountEmail: String? = null,
    ) : PickerAuthorization() {
        override fun toString(): String = "Granted(scopes=$grantedScopes)"
    }

    /** The user must pick an account and consent: launch [intentSender] (IntentSenderRequest). */
    data class NeedsConsent(val intentSender: IntentSender) : PickerAuthorization()
}

/**
 * The system account picker of Google Play services, the Synchro's only sign-in, on the box and the
 * phone alike; [PlayServicesAccountPicker] on the device, a fake in tests.
 */
interface AccountPicker {
    /** Whether Play services can run the picker here; [GoogleFailure.PLAY_SERVICES_UNAVAILABLE] otherwise. */
    fun availability(): GoogleResult<Unit>

    /**
     * Asks Play services for [scope]: granted silently when the user already consented. [accountEmail]
     * pins the Google account chosen at sign-in (`AuthorizationRequest.Builder.setAccount`), so a device
     * with several accounts never switches or prompts; null on the first sign-in (the picker lists them).
     */
    suspend fun authorize(scope: String, accountEmail: String?): GoogleResult<PickerAuthorization>

    /** Reads the consent screen's result `Intent`. */
    fun fromConsentResult(data: Intent?): GoogleResult<PickerAuthorization.Granted>

    /** Drops [accessToken] from Play services' cache, so the next [authorize] gets a fresh one. */
    suspend fun clearToken(accessToken: String)
}

/** Maps a Play services status (code and message) to a [GoogleFailure]; pure, tested on the JVM. */
internal object PickerStatus {
    /** Play services' word when no Android OAuth client matches the package and signing SHA-1. */
    const val UNREGISTERED = "UNREGISTERED_ON_API_CONSOLE"

    fun failure(statusCode: Int, message: String?): GoogleFailure = when {
        // DEVELOPER_ERROR (10), or another code carrying the word (Play services logged it on the
        // Bbox, 2026-12-17; the code the app gets is still to read): no client for the build's
        // SHA-1, the legacy one under key rotation. See docs/setup/google-sync.md.
        statusCode == CommonStatusCodes.DEVELOPER_ERROR -> GoogleFailure.NOT_REGISTERED
        message?.contains(UNREGISTERED) == true -> GoogleFailure.NOT_REGISTERED
        statusCode == CommonStatusCodes.NETWORK_ERROR -> GoogleFailure.OFFLINE
        statusCode == CommonStatusCodes.CANCELED -> GoogleFailure.DENIED
        statusCode == CommonStatusCodes.SIGN_IN_REQUIRED -> GoogleFailure.NEEDS_SIGN_IN
        statusCode == CommonStatusCodes.API_NOT_CONNECTED ||
            statusCode == CommonStatusCodes.SERVICE_DISABLED ||
            statusCode == CommonStatusCodes.SERVICE_VERSION_UPDATE_REQUIRED -> GoogleFailure.PLAY_SERVICES_UNAVAILABLE
        else -> GoogleFailure.SERVICE
    }
}

/**
 * [AccountPicker] over Google Identity Services' `AuthorizationClient` (play-services-auth 20.7.0,
 * the first release with it). It uses the Android OAuth client registered for the package and the
 * SHA-1 Play services reads, the legacy debug key's under v3 key rotation: no secret in the app. Needs Google Play services on the device (the Bbox and
 * the phones have it).
 */
class PlayServicesAccountPicker(context: Context) : AccountPicker {

    private val appContext = context.applicationContext
    private val client by lazy { Identity.getAuthorizationClient(appContext) }

    override fun availability(): GoogleResult<Unit> {
        val status = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appContext)
        return if (status == ConnectionResult.SUCCESS) {
            GoogleResult.Ok(Unit)
        } else {
            // SERVICE_MISSING 1, SERVICE_VERSION_UPDATE_REQUIRED 2, SERVICE_DISABLED 3, SERVICE_INVALID 9,
            // API_UNAVAILABLE 16, SERVICE_UPDATING 18…
            GoogleResult.Err(GoogleFailure.PLAY_SERVICES_UNAVAILABLE, "Play services: status $status")
        }
    }

    override suspend fun authorize(scope: String, accountEmail: String?): GoogleResult<PickerAuthorization> {
        val request = AuthorizationRequest.Builder()
            .setRequestedScopes(listOf(Scope(scope)))
            .apply { if (accountEmail != null) setAccount(Account(accountEmail, GOOGLE_ACCOUNT_TYPE)) }
            .build()
        return when (val outcome = awaitTask(client.authorize(request))) {
            is GoogleResult.Err -> outcome
            is GoogleResult.Ok -> toAuthorization(outcome.value)
        }
    }

    override fun fromConsentResult(data: Intent?): GoogleResult<PickerAuthorization.Granted> {
        if (data == null) return GoogleResult.Err(GoogleFailure.DENIED, "account picker: cancelled")
        return try {
            when (val answer = toAuthorization(client.getAuthorizationResultFromIntent(data))) {
                is GoogleResult.Err -> answer
                is GoogleResult.Ok -> (answer.value as? PickerAuthorization.Granted)?.let { GoogleResult.Ok(it) }
                    ?: GoogleResult.Err(GoogleFailure.SERVICE, "account picker: still needs consent")
            }
        } catch (e: ApiException) {
            apiFailure(e)
        }
    }

    override suspend fun clearToken(accessToken: String) {
        withContext(Dispatchers.IO) {
            try {
                GoogleAuthUtil.clearToken(appContext, accessToken)
            } catch (e: Exception) {
                // Best effort: a token Play services no longer caches needs no clearing.
            }
        }
    }

    private fun toAuthorization(result: AuthorizationResult): GoogleResult<PickerAuthorization> {
        val pending = result.pendingIntent
        if (result.hasResolution() && pending != null) {
            return GoogleResult.Ok(PickerAuthorization.NeedsConsent(pending.intentSender))
        }
        val token = result.accessToken
        return if (token.isNullOrEmpty()) {
            GoogleResult.Err(GoogleFailure.SERVICE, "account picker: no access token")
        } else {
            GoogleResult.Ok(
                PickerAuthorization.Granted(
                    token,
                    result.grantedScopes?.takeIf { it.isNotEmpty() },
                    result.toGoogleSignInAccount()?.email?.takeIf { it.isNotBlank() },
                ),
            )
        }
    }

    private suspend fun <T> awaitTask(task: Task<T>): GoogleResult<T> = suspendCancellableCoroutine { cont ->
        task.addOnSuccessListener { cont.resume(GoogleResult.Ok(it)) }
        task.addOnFailureListener { e ->
            cont.resume(
                when (e) {
                    is ApiException -> apiFailure(e)
                    is IOException -> GoogleResult.Err(GoogleFailure.OFFLINE, "account picker: network failure")
                    else -> GoogleResult.Err(GoogleFailure.SERVICE, "account picker: ${e.javaClass.simpleName}")
                },
            )
        }
        task.addOnCanceledListener { cont.resume(GoogleResult.Err(GoogleFailure.DENIED, "account picker: cancelled")) }
    }

    private fun apiFailure(e: ApiException): GoogleResult.Err {
        val text = listOfNotNull(e.status.statusMessage, e.message).joinToString(" ")
        val failure = PickerStatus.failure(e.statusCode, text)
        // Only our own marker goes to the log, never Google's raw message.
        val marker = if (PickerStatus.UNREGISTERED in text) " (${PickerStatus.UNREGISTERED})" else ""
        return GoogleResult.Err(failure, "account picker: status ${e.statusCode}$marker")
    }

    private companion object {
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
    }
}

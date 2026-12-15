package com.replaybox.core.google

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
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
sealed class PhoneAuthorization {
    /** Access granted; [toString] hides the token. */
    data class Granted(val accessToken: String) : PhoneAuthorization() {
        override fun toString(): String = "Granted"
    }

    /** The user must pick an account and consent: launch [intentSender] (IntentSenderRequest). */
    data class NeedsConsent(val intentSender: IntentSender) : PhoneAuthorization()
}

/** The phone's account picker; [PlayServicesPhoneAuthorizer] on the device, a fake in tests. */
interface PhoneAuthorizer {
    /** Asks Play services for [scope]: granted silently when the user already consented. */
    suspend fun authorize(scope: String): GoogleResult<PhoneAuthorization>

    /** Reads the consent screen's result `Intent`. */
    fun fromConsentResult(data: Intent?): GoogleResult<PhoneAuthorization.Granted>

    /** Drops [accessToken] from Play services' cache, so the next [authorize] gets a fresh one. */
    suspend fun clearToken(accessToken: String)
}

/**
 * [PhoneAuthorizer] over Google Identity Services' `AuthorizationClient` (play-services-auth 20.7.0,
 * the first release with it). It uses the Android OAuth client registered for `com.replaybox` and the
 * release key's SHA-1: no secret in the app. Needs Google Play services on the device.
 */
class PlayServicesPhoneAuthorizer(context: Context) : PhoneAuthorizer {

    private val appContext = context.applicationContext
    private val client by lazy { Identity.getAuthorizationClient(appContext) }

    override suspend fun authorize(scope: String): GoogleResult<PhoneAuthorization> {
        val request = AuthorizationRequest.Builder().setRequestedScopes(listOf(Scope(scope))).build()
        return when (val outcome = awaitTask(client.authorize(request))) {
            is GoogleResult.Err -> outcome
            is GoogleResult.Ok -> toAuthorization(outcome.value)
        }
    }

    override fun fromConsentResult(data: Intent?): GoogleResult<PhoneAuthorization.Granted> {
        if (data == null) return GoogleResult.Err(GoogleFailure.DENIED, "account picker: cancelled")
        return try {
            val token = client.getAuthorizationResultFromIntent(data).accessToken
            if (token.isNullOrEmpty()) {
                GoogleResult.Err(GoogleFailure.SERVICE, "account picker: no access token")
            } else {
                GoogleResult.Ok(PhoneAuthorization.Granted(token))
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

    private fun toAuthorization(result: AuthorizationResult): GoogleResult<PhoneAuthorization> {
        val pending = result.pendingIntent
        if (result.hasResolution() && pending != null) {
            return GoogleResult.Ok(PhoneAuthorization.NeedsConsent(pending.intentSender))
        }
        val token = result.accessToken
        return if (token.isNullOrEmpty()) {
            GoogleResult.Err(GoogleFailure.SERVICE, "account picker: no access token")
        } else {
            GoogleResult.Ok(PhoneAuthorization.Granted(token))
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
        val failure = when (e.statusCode) {
            CommonStatusCodes.NETWORK_ERROR -> GoogleFailure.OFFLINE
            CommonStatusCodes.CANCELED -> GoogleFailure.DENIED
            CommonStatusCodes.SIGN_IN_REQUIRED -> GoogleFailure.NEEDS_SIGN_IN
            else -> GoogleFailure.SERVICE
        }
        return GoogleResult.Err(failure, "account picker: status ${e.statusCode}")
    }
}

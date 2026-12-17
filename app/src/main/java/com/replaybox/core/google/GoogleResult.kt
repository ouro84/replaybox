package com.replaybox.core.google

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Why a Google step failed; the UI (PR F) picks its French text and its next action from it. */
enum class GoogleFailure {
    /** No network: try again when the device is back online. */
    OFFLINE,

    /** Signed out, grant revoked (`invalid_grant`), scope withdrawn: the user must sign in again. */
    NEEDS_SIGN_IN,

    /** Google is busy (rate limit, 408, 429, 5xx): try again later, nothing is lost. */
    RETRY_LATER,

    /** The user's Drive is full (`storageQuotaExceeded`): the user must free space, retrying alone won't do. */
    DRIVE_FULL,

    /** Google Play services is missing, disabled, too old or not connected: the account picker can't run. */
    PLAY_SERVICES_UNAVAILABLE,

    /** The sync file is gone (deleted from another device). */
    NOT_FOUND,

    /** The sync file changed since it was read: download, merge again, then write. */
    CONFLICT,

    /** The user backed out of the account picker, or refused (or unticked) the access on the consent screen. */
    DENIED,

    /**
     * Replaybox isn't set up with Google: no Android OAuth client matches the package and the
     * signing SHA-1 Play services reads (`DEVELOPER_ERROR`, « UNREGISTERED_ON_API_CONSOLE »), or
     * the Drive API is off in the Cloud project (403 `accessNotConfigured` / `SERVICE_DISABLED`).
     * A problem on our side, not the user's account; retrying won't help.
     */
    SETUP,

    /** Anything else (an unexpected answer). */
    SERVICE,
}

/**
 * Outcome of a Google call. Nothing throws out of `core.google`: failures are values. [Err.message]
 * is short English for logs and Santé, free of tokens, codes and e-mail addresses.
 */
sealed class GoogleResult<out T> {
    data class Ok<out T>(val value: T) : GoogleResult<T>()
    data class Err(val failure: GoogleFailure, val message: String) : GoogleResult<Nothing>()
}

inline fun <T, R> GoogleResult<T>.andThen(next: (T) -> GoogleResult<R>): GoogleResult<R> = when (this) {
    is GoogleResult.Ok -> next(value)
    is GoogleResult.Err -> this
}

inline fun <T, R> GoogleResult<T>.map(transform: (T) -> R): GoogleResult<R> = andThen { GoogleResult.Ok(transform(it)) }

/** A raw HTTP answer: status, body text and the server's `Date` header (epoch ms, null when absent). */
internal data class HttpAnswer(val code: Int, val body: String, val date: Long? = null) {
    val isSuccessful: Boolean get() = code in 200..299

    /** The body can hold tokens or the user's sync data: never printed. */
    override fun toString(): String = "HttpAnswer(code=$code, body=${body.length} chars)"
}

/** Runs [request] off the main thread; an IOException (no network, timeout) becomes [GoogleFailure.OFFLINE]. */
internal suspend fun OkHttpClient.send(request: Request, step: String): GoogleResult<HttpAnswer> =
    withContext(Dispatchers.IO) {
        try {
            newCall(request).execute().use { response ->
                GoogleResult.Ok(
                    HttpAnswer(response.code, response.body?.string().orEmpty(), response.headers.getDate("Date")?.time),
                )
            }
        } catch (e: IOException) {
            GoogleResult.Err(GoogleFailure.OFFLINE, "$step: network failure (${e.javaClass.simpleName})")
        }
    }

internal object GoogleJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseObject(body: String): JsonObject? =
        runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()

    fun str(obj: JsonObject?, name: String): String? =
        (obj?.get(name) as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content

    fun long(obj: JsonObject?, name: String): Long? = str(obj, name)?.toLongOrNull()
}

/** Monotonic milliseconds (not wall time): token expiries. */
internal fun monotonicMillis(): Long = System.nanoTime() / 1_000_000

/** Default client of the Google calls. */
internal fun defaultGoogleHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .build()

package com.replaybox.provider.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** How long one request may take, body included. Per try: a retry starts again from nothing. */
object Deadlines {
    const val REQUEST_MS = 20_000L

    /** A page of several MB (a TF1 Index page, a France TV Programme), on a slow line. */
    const val BIG_PAGE_MS = 60_000L
}

/**
 * Sends [request] and gives what [read] makes of the answer. Past [withinMs], body included, it fails
 * with an `InterruptedIOException`: a `withTimeout` would throw a CancellationException, which the
 * player and the Santé take for a viewer who left. A caller that leaves cancels the request.
 *
 * `execute` and not `enqueue`: OkHttp queues the sixth enqueued request to a host, so the Épisodes
 * the viewer waits for would stand behind the big pages of a background refresh.
 */
internal suspend fun <T> OkHttpClient.fetch(request: Request, withinMs: Long, read: (Response) -> T): T =
    withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { waiting ->
            val call = newCall(request)
            call.timeout().timeout(withinMs, TimeUnit.MILLISECONDS)
            waiting.invokeOnCancellation { call.cancel() }
            // Once cancelled, this result (« Canceled ») is dropped: the caller gets its CancellationException.
            waiting.resumeWith(runCatching { call.execute().use(read) })
        }
    }

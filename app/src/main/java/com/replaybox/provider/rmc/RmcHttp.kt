package com.replaybox.provider.rmc

import com.replaybox.provider.tf1.Tf1Http
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class RmcHttpException(val code: Int, message: String) : Exception(message)

/** HTTP layer of RMC+ (SPEC « Direct RMC/BFM »): the timetable needs no account, a Flux does. */
class RmcHttp(private val client: OkHttpClient = defaultClient()) {

    /** The timetable of every Chaîne of RMC+, whichever page is asked. */
    suspend fun timetable(): String = get("/page?page_type=direct&page_id=bfmtv&model=web", token = null)

    /** The player of the Chaîne [code]; without a right to it, an answer with no `video`. */
    suspend fun player(code: String, token: String): String =
        get("/composant/contenu/$code?source=cms&type=player&model=web", token)

    /**
     * GET [path]; non-2xx gives [RmcHttpException]. No error holds [token]. The request ends with its
     * caller: BFM TV does not wait for a slow answer.
     */
    private suspend fun get(path: String, token: String?): String {
        val request = Request.Builder().url(HOST + path).header("User-Agent", Tf1Http.BROWSER_UA)
        if (token != null) request.header("Authorization", "Bearer $token")
        val call = client.newCall(request.build())
        val (code, body) = suspendCancellableCoroutine<Pair<Int, String>> { waiting ->
            waiting.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    val answer = runCatching { response.use { it.code to it.body?.string().orEmpty() } }
                    answer.fold({ waiting.resume(it) }, { waiting.resumeWithException(it) })
                }
            })
        }
        if (code !in 200..299) throw RmcHttpException(code, "HTTP $code for $path")
        return body
    }

    companion object {
        private const val HOST = "https://bff.rmcplus.fr/v1"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}

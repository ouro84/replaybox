package com.replaybox.provider.rmc

import com.replaybox.provider.api.ServerReached
import com.replaybox.provider.api.UnreachableException
import com.replaybox.provider.tf1.Tf1Http
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class RmcHttpException(val code: Int, message: String) : Exception(message) {
    /** RMC+ does not want this request: asking again would only make it worse. */
    val isRefusal: Boolean get() = code == 401 || code == 403 || code == 429

    /** No such page: an address it does not know answers 400, a page it no longer has 404. */
    val isGone: Boolean get() = code == 400 || code == 404
}

/** HTTP layer of RMC+ (SPEC « Direct RMC/BFM », « Provider RMC+ »): a Flux needs the account, the rest does not. */
class RmcHttp(client: OkHttpClient = defaultClient()) {

    private val client = ServerReached.watching(client)

    /** The timetable of every Chaîne of RMC+, whichever page is asked. */
    suspend fun timetable(): String = get("/page?page_type=direct&page_id=bfmtv&model=web", token = null)

    /** A page of lists: [HOME], a category or a Chaîne. */
    suspend fun page(id: String): String =
        get(if (id == HOME) "/page?page_id=$HOME&model=web" else "/page?page_type=default&page_id=$id&page_size=50&model=web", token = null)

    /** The whole list at [endpoint], an address of RMC+'s own: its first [LIST_SIZE] titles. No page follows. */
    suspend fun wholeList(endpoint: String): String {
        val url = (HOST + endpoint).toHttpUrl().newBuilder()
            .setQueryParameter("page_size", LIST_SIZE.toString())
            .setQueryParameter("model", "web")
            .build()
        return get(url.toString().removePrefix(HOST), token = null)
    }

    /** The page of a Programme: its Saisons and their Épisodes. */
    suspend fun programme(id: String): String = get("/page?page_type=fip&page_id=$id&model=web", token = null)

    /** The player of the Chaîne or the Épisode [code]; without a right to it, an answer with no `video`. */
    suspend fun player(code: String, token: String): String =
        get("/composant/contenu/$code?source=cms&type=player&model=web", token)

    /**
     * GET [path]; non-2xx gives [RmcHttpException], a box without a network [UnreachableException]. No
     * error holds [token]. The request ends with its caller: BFM TV does not wait for a slow answer.
     */
    private suspend fun get(path: String, token: String?): String {
        val server = ServerReached()
        val request = Request.Builder().url(HOST + path).header("User-Agent", Tf1Http.BROWSER_UA).tag(ServerReached::class.java, server)
        if (token != null) request.header("Authorization", "Bearer $token")
        val call = client.newCall(request.build())
        val (code, body) = suspendCancellableCoroutine<Pair<Int, String>> { waiting ->
            waiting.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) =
                    waiting.resumeWithException(if (server.made) e else UnreachableException("Connexion à RMC+ impossible.", e))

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
        const val HOME = "accueil"

        /** The longest list RMC+ was seen to give (2027-01-01): 700 is refused, and nothing reads further. */
        const val LIST_SIZE = 200

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}

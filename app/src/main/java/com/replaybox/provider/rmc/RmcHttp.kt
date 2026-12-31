package com.replaybox.provider.rmc

import com.replaybox.provider.tf1.Tf1Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class RmcHttpException(val code: Int, message: String) : Exception(message)

/** HTTP layer of RMC+ (SPEC « Direct RMC/BFM »): the timetable needs no account, a Flux does. */
class RmcHttp(private val client: OkHttpClient = defaultClient()) {

    /** The timetable of every Chaîne of RMC+, whichever page is asked. */
    suspend fun timetable(): String = get("/page?page_type=direct&page_id=bfmtv&model=web", token = null)

    /** The player of the Chaîne [code]; without a right to it, an answer with no `video`. */
    suspend fun player(code: String, token: String): String =
        get("/composant/contenu/$code?source=cms&type=player&model=web", token)

    /** GET [path]; non-2xx gives [RmcHttpException]. No error holds [token]. */
    private suspend fun get(path: String, token: String?): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(HOST + path).header("User-Agent", Tf1Http.BROWSER_UA)
        if (token != null) request.header("Authorization", "Bearer $token")
        client.newCall(request.build()).execute().use { response ->
            val body = response.body?.string()
            if (!response.isSuccessful || body == null) throw RmcHttpException(response.code, "HTTP ${response.code} for $path")
            body
        }
    }

    companion object {
        private const val HOST = "https://bff.rmcplus.fr/v1"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}

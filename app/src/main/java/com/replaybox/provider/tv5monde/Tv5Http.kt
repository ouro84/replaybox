package com.replaybox.provider.tv5monde

import com.replaybox.provider.api.UnreachableException
import okhttp3.OkHttpClient
import java.io.IOException

class Tv5HttpException(val code: Int, val reason: String? = null) : IOException("HTTP $code") {
    val isRefusal: Boolean get() = false
}

class Tv5UnreachableException(cause: Throwable? = null) : UnreachableException("Connexion à TV5MONDE+ impossible.", cause)

class Tv5UnreadableException : IOException("Réponse illisible de TV5MONDE+.")

class Tv5Request(val url: String, val bearer: String? = null, val json: String? = null)

fun interface Tv5Transport {
    suspend fun send(request: Tv5Request): String
}

enum class Tv5Type { TV_SHOW, MOVIE }

class Tv5Http(private val transport: Tv5Transport = OkHttpTv5Transport(), private val retryDelayMs: Long = 500)

class OkHttpTv5Transport(
    private val client: OkHttpClient = OkHttpClient(),
    private val maxBytes: Long = 0,
) : Tv5Transport {
    override suspend fun send(request: Tv5Request): String = TODO("TV5MONDE+")
}

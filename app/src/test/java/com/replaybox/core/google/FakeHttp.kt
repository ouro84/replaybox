package com.replaybox.core.google

import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException

/** A fixture from `src/test/resources/fixtures/`. */
fun fixture(name: String): String =
    FakeHttp::class.java.getResourceAsStream("/fixtures/$name")!!.readBytes().decodeToString()

/**
 * Fake Google endpoints behind an OkHttp interceptor (AGENTS.md: zero network in unit tests).
 * Answers are served in order from a queue; every request is recorded with its body.
 */
class FakeHttp {

    data class Recorded(
        val method: String,
        val url: HttpUrl,
        val authorization: String?,
        val contentType: String?,
        val body: String,
        val headers: Headers,
    )

    private sealed class Reply {
        data class Answer(val code: Int, val body: String, val headers: Map<String, String> = emptyMap()) : Reply()
        object Offline : Reply()
    }

    val requests = mutableListOf<Recorded>()

    /** Runs as each request arrives, before its answer (to observe state mid-call). */
    var onRequest: ((Recorded) -> Unit)? = null
    private val replies = ArrayDeque<Reply>()

    fun enqueue(code: Int, fixtureName: String? = null) {
        replies.addLast(Reply.Answer(code, fixtureName?.let(::fixture).orEmpty()))
    }

    fun enqueueBody(code: Int, body: String, headers: Map<String, String> = emptyMap()) {
        replies.addLast(Reply.Answer(code, body, headers))
    }

    fun enqueueOffline() {
        replies.addLast(Reply.Offline)
    }

    val pending: Int get() = replies.size

    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()
            val body = request.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            val recorded = Recorded(
                request.method,
                request.url,
                request.header("Authorization"),
                request.body?.contentType()?.toString(),
                body,
                request.headers,
            )
            requests += recorded
            onRequest?.invoke(recorded)
            when (val reply = replies.removeFirstOrNull() ?: error("No answer queued for ${request.method} ${request.url}")) {
                Reply.Offline -> throw IOException("offline (fake)")
                is Reply.Answer -> Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(reply.code)
                    .message("fake")
                    .apply { reply.headers.forEach { (name, value) -> header(name, value) } }
                    .body(reply.body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            }
        })
        .build()
}

/** Form fields of an `application/x-www-form-urlencoded` body. */
fun formFields(body: String): Map<String, String> = body.split('&').filter { it.isNotEmpty() }.associate {
    val (k, v) = it.split('=', limit = 2)
    java.net.URLDecoder.decode(k, "UTF-8") to java.net.URLDecoder.decode(v, "UTF-8")
}

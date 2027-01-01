package com.replaybox.provider.tv5monde

import com.replaybox.provider.api.ReachedServer
import com.replaybox.provider.api.UnreachableException
import com.replaybox.provider.arte.OkHttpArteTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * TV5MONDE+ answered [code] instead of a document. [reason] is the word its answer gives
 * (`UNKNOWN_ASSET`), nothing else of it: the message reaches the Santé line.
 */
class Tv5HttpException(val code: Int, val reason: String? = null) : IOException(listOfNotNull("HTTP $code", reason).joinToString(" ")) {
    /** TV5MONDE+ does not want this request: asking again would only make it worse. */
    val isRefusal: Boolean get() = code == 401 || code == 403 || code == 429
}

/** No connection to TV5MONDE+ was made: nothing was asked, so it is no failure of its own. */
class Tv5UnreachableException(cause: Throwable? = null) : UnreachableException("Connexion à TV5MONDE+ impossible.", cause)

/** An answer that is not the expected JSON. Without its cause: a parser quotes what it read, a session included. */
class Tv5UnreadableException : IOException("Réponse illisible de TV5MONDE+.")

/** A GET, or a POST of [json]. Not a data class: [bearer] must not come out of a toString. */
class Tv5Request(val url: String, val bearer: String? = null, val json: String? = null)

/** The body of a 2xx answer, or [Tv5HttpException] / [IOException]. */
fun interface Tv5Transport {
    suspend fun send(request: Tv5Request): String
}

enum class Tv5Type { TV_SHOW, MOVIE }

/**
 * HTTP layer of the TV5MONDE+ Provider (SPEC « Provider TV5MONDE+ »): the public catalogue, then the
 * anonymous session and the Flux it opens. One retry at most, for a network error or a 5xx, never for a
 * refusal nor for the session and the Flux (the player does that one).
 */
class Tv5Http(
    private val transport: Tv5Transport = OkHttpTv5Transport(),
    private val retryDelayMs: Long = RETRY_DELAY_MS,
) {
    /** Page [number] of the Programmes or films published for France, newest first. [mayRetry]: whether one more request may leave. */
    suspend fun listing(type: Tv5Type, number: Int, mayRetry: (IOException) -> Boolean = { true }): String = get(
        "$V1/content/asset?assetType=$type&pageSize=$PAGE_SIZE&pageNumber=$number&$FOR_FRANCE&fieldSet=PARTIAL" +
            "&includeFields=$LISTING_FIELDS",
        mayRetry,
    )

    /** One Programme with its Saisons and Épisodes, or one film. */
    suspend fun programme(id: String): String = get(
        "$V1/content/asset/${checked(id)}?includeSeasons=true&includeEpisodes=true&fieldSet=PARTIAL&includeFields=$PROGRAMME_FIELDS",
    )

    suspend fun search(query: String): String = get(
        "$V1/content/search/query/${encode(query)}?types=TV_SHOW,MOVIE&pageSize=$SEARCH_SIZE&$FOR_FRANCE&fieldSet=PARTIAL" +
            "&includeFields=$SEARCH_FIELDS",
    )

    /** An anonymous session, as the site opens one: [deviceId] is made by the app. */
    suspend fun signIn(deviceId: String): Tv5Token {
        val body = transport.send(Tv5Request("$V2/auth/anonymous", json = device(deviceId)))
        return parsed { Tv5Parsers.session(body) }
    }

    /** The Flux of [asset], live only: never cached. */
    suspend fun play(asset: String, token: String): String {
        val entitlement = "$V2/entitlement/${checked(asset)}"
        transport.send(Tv5Request("$entitlement/entitle", bearer = token))
        return transport.send(Tv5Request("$entitlement/play?supportedFormats=dash&supportedDrms=widevine", bearer = token))
    }

    /** An unreadable answer is a failed request like any other. */
    inline fun <T> parsed(parse: () -> T): T = try {
        parse()
    } catch (_: IllegalArgumentException) {
        throw Tv5UnreadableException()
    }

    private suspend fun get(url: String, mayRetry: (IOException) -> Boolean = { true }): String = try {
        transport.send(Tv5Request(url))
    } catch (error: IOException) {
        if ((error is Tv5HttpException && error.code < 500) || !mayRetry(error)) throw error
        delay(retryDelayMs)
        transport.send(Tv5Request(url))
    }

    companion object {
        private const val UNIT = "customer/TV5MONDE/businessunit/TV5MONDEplus"
        const val V1 = "https://api.tv5mondeplus.com/v1/$UNIT"
        const val V2 = "https://api.tv5mondeplus.com/v2/$UNIT"
        const val PAGE_SIZE = 100
        private const val SEARCH_SIZE = 20
        private const val RETRY_DELAY_MS = 500L
        private const val FOR_FRANCE = "onlyPublished=true&allowedCountry=FR"

        /** PARTIAL leaves these out, or gives them without what tells a poster from a logo. */
        private val IMAGES = listOf("url", "type", "orientation", "width").map { "localized.images.$it" }
        private val PUBLICATIONS = listOf("publicationDate", "fromDate", "toDate", "countries", "products").map { "publications.$it" }
        private val LISTING_FIELDS = (listOf("tags") + IMAGES + listOf("publications.publicationDate", "publications.products")).joinToString(",")
        private val PROGRAMME_FIELDS = (
            listOf("tags", "duration") + IMAGES + PUBLICATIONS +
                listOf("season", "seasonId", "localized.locale", "localized.title").map { "seasons.$it" } +
                (
                    listOf("assetId", "duration", "episode") +
                        listOf("locale", "title", "description", "shortDescription").map { "localized.$it" } + IMAGES + PUBLICATIONS
                    ).map { "seasons.episodes.$it" }
            ).joinToString(",")
        private val SEARCH_FIELDS = (listOf("tags") + IMAGES + PUBLICATIONS).joinToString(",") { "asset.$it" }

        /** Ids also arrive from stored rows (Favoris, Synchro): nothing but an id reaches a path. */
        private fun checked(id: String): String {
            require(isId(id)) { "Not a TV5MONDE+ id" }
            return id
        }

        internal fun isId(id: String): Boolean = ID.matches(id)

        private val ID = Regex("[A-Za-z0-9_-]+")

        private fun encode(value: String): String =
            java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

        /** What the site sends for a browser, without a word about this device or this app. */
        private fun device(id: String): String = buildJsonObject {
            put("deviceId", id)
            putJsonObject("device") {
                put("type", "WEB")
                put("os", "Android")
                for (key in listOf("name", "model", "manufacturer")) put(key, "web")
                put("osVersion", "1")
                put("width", 1920)
                put("height", 1080)
            }
        }.toString()
    }
}

/** The real network. Cancelling the caller cancels the call, as on Arte. */
class OkHttpTv5Transport(
    client: OkHttpClient = defaultClient(),
    private val maxBytes: Long = MAX_BYTES,
) : Tv5Transport {
    private val client = ReachedServer.listenedBy(client)

    override suspend fun send(request: Tv5Request): String = withContext(Dispatchers.IO) {
        val reached = ReachedServer()
        val sent = Request.Builder().url(request.url).header("User-Agent", OkHttpArteTransport.BROWSER_UA).tag(ReachedServer::class.java, reached)
            .apply {
                request.bearer?.let { header("Authorization", "Bearer $it") }
                request.json?.let { post(it.toRequestBody(JSON)) }
            }
            .build()
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(sent)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(if (reached.made) e else Tv5UnreachableException(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val body = runCatching { response.use(::read) }
                    if (!continuation.isActive) return
                    body.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }
    }

    private fun read(response: Response): String {
        val body = response.body
        if (!response.isSuccessful || body == null) {
            // Its `message` alone, and only when it is one word in capitals: nothing else of an answer is told.
            val told = runCatching {
                body?.source()?.let { it.request(MAX_ERROR_BYTES); it.buffer.readUtf8(minOf(it.buffer.size, MAX_ERROR_BYTES)) }
            }.getOrNull()
            throw Tv5HttpException(response.code, told?.let(Tv5Parsers::reason))
        }
        val source = body.source()
        // Capped: a body past the limit fails instead of exhausting the heap.
        if (source.request(maxBytes + 1)) throw IOException("Response body over $maxBytes bytes")
        return source.readUtf8()
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val MAX_ERROR_BYTES = 4_096L

        /** A page of 100 films is 610 KB; a daily news Programme holds many more Épisodes than the ones measured. */
        const val MAX_BYTES = 8L * 1024 * 1024

        /** Short, as on Arte: refreshed last, and a server that is down must fail fast. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

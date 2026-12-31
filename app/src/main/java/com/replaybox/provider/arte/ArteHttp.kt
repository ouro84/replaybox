package com.replaybox.provider.arte

import com.replaybox.provider.api.BackgroundWork
import com.replaybox.provider.api.RefreshPausedException
import com.replaybox.provider.api.UnreachableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Arte answered [code] instead of a document; the message carries no URL (it reaches the Santé line). */
class ArteHttpException(val code: Int) : IOException("HTTP $code") {
    /** Arte does not want this request: asking again would only make it worse. */
    val isRefusal: Boolean get() = code == 403 || code == 429
}

/**
 * No connection to Arte was made (unknown host, no route, refused, no network): nothing was asked,
 * so it is no failure of Arte's. In French, as [ArteUnreadableException].
 */
class ArteUnreachableException(cause: Throwable? = null) : UnreachableException("Connexion à Arte impossible.", cause)

/** An answer that is not the expected JSON (a proxy page). In French: the player and Santé show it as it is. */
class ArteUnreadableException(cause: Throwable) : IOException("Réponse illisible d'Arte.", cause)

/** One anonymous GET: the body of a 2xx answer, or [ArteHttpException] / [IOException]. */
fun interface ArteTransport {
    suspend fun get(url: String): String
}

/**
 * HTTP layer of the Arte Provider (SPEC « Provider Arte »): anonymous GETs with a browser UA.
 * The owner accepted this API on condition that calls stay limited, so the limits live here:
 * at most [MAX_PARALLEL] requests at a time whatever the caller, one retry at most, and only for
 * a network error or a 5xx (never for a refusal: 403, 429). A request sent in [BackgroundWork],
 * retries included, first asks the [budget]; one that found no network is given back, not retried.
 */
class ArteHttp(
    private val transport: ArteTransport = OkHttpArteTransport(),
    private val retryDelayMs: Long = RETRY_DELAY_MS,
    val budget: ArteBudget = ArteBudget(),
) {
    private val gate = Semaphore(MAX_PARALLEL)

    /** One page of the catalogue zone, newest first. */
    suspend fun listing(category: String, subcategory: String?, page: Int): ArteContent =
        parsed(get(listingUrl(category, subcategory, page)), ArteParsers::content)

    suspend fun search(query: String, page: Int): ArteContent =
        parsed(get("$EMAC/zones/$SEARCH_ZONE/content?query=${encode(query)}&page=$page"), ArteParsers::content)

    suspend fun collection(id: String): ArtePage = parsed(get("$EMAC/collections/${checked(id)}/"), ArteParsers::page)

    suspend fun program(id: String): ArtePage = parsed(get("$EMAC/programs/${checked(id)}/"), ArteParsers::page)

    /** What Arte broadcasts on [day], from 5 in the morning to the next one's. */
    suspend fun guide(day: LocalDate): List<ArteSlot> = parsed(get("$EMAC/pages/TV_GUIDE/?day=$day"), ArteParsers::guide)

    /** The next page of a zone, from its own `pagination.links.next`; null when it leaves the API. */
    suspend fun next(link: String): ArteContent? =
        if (isZoneLink(link)) parsed(get(link), ArteParsers::content) else null

    /** Flux, live only: never cached, and never retried here (the player does). */
    suspend fun config(programId: String): String =
        gate.withPermit { transport.get("$PLAYER/config/fr/${checked(programId)}") }

    /** An unreadable answer is a failed request like any other. */
    inline fun <T> parsed(body: String, parse: (String) -> T): T = try {
        parse(body)
    } catch (error: IllegalArgumentException) {
        throw ArteUnreadableException(error)
    }

    private suspend fun get(url: String): String = gate.withPermit {
        try {
            send(url)
        } catch (error: IOException) {
            if (error is RefreshPausedException || (error is ArteHttpException && error.code < 500)) throw error
            if (error is ArteUnreachableException && BackgroundWork.isIn(coroutineContext)) throw error
            delay(retryDelayMs)
            send(url)
        }
    }

    private suspend fun send(url: String): String {
        val sentAt = if (!BackgroundWork.isIn(coroutineContext)) null else {
            budget.spend(kept = if (coroutineContext[ListingPass.Key] != null) 0 else ArteBudget.LISTING_RESERVE)
        }
        return try {
            transport.get(url)
        } catch (error: ArteUnreachableException) {
            sentAt?.let(budget::giveBack)
            throw error
        } catch (error: ArteHttpException) {
            if (error.isRefusal) budget.refused()
            throw error
        }
    }

    companion object {
        const val EMAC = "https://api.arte.tv/api/emac/v4/fr/web"
        const val PLAYER = "https://api.arte.tv/api/player/v2"
        const val LISTING_ZONE = "2b1c7f03-310c-4f7f-89fb-7a495575918e"
        const val SEARCH_ZONE = "167d478a-b668-42a3-b88a-f01a436c7394"
        const val MAX_PARALLEL = 4
        const val RETRY_DELAY_MS = 500L

        fun listingUrl(category: String, subcategory: String?, page: Int): String {
            val sub = subcategory?.let { "&subcategories=$it" }.orEmpty()
            return "$EMAC/zones/$LISTING_ZONE/content?category=$category$sub&page=$page"
        }

        /** Ids also arrive from stored rows (Favoris, Synchro): nothing but an id reaches a path. */
        private fun checked(id: String): String {
            require(isId(id)) { "Not an Arte id" }
            return id
        }

        internal fun isId(id: String): Boolean = ID.matches(id)

        private val ID = Regex("[A-Za-z0-9-]+")

        internal fun isZoneLink(link: String): Boolean {
            val url = link.toHttpUrlOrNull() ?: return false
            return url.isHttps && url.host == "api.arte.tv" && url.encodedPath.startsWith("/api/emac/v4/fr/web/zones/")
        }

        private fun encode(value: String): String =
            java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
    }
}

/**
 * The real network. Cancelling the caller cancels the call: a search left behind by the next
 * key press, or cut by its timeout, must not keep the box waiting on a slow Arte.
 */
class OkHttpArteTransport(
    client: OkHttpClient = defaultClient(),
    private val maxBytes: Long = MAX_BYTES,
) : ArteTransport {
    private val client = client.newBuilder().eventListenerFactory { it.request().tag(Connection::class.java) ?: EventListener.NONE }.build()

    /** Whether a call got as far as a server: without that, its failure is the box's network ([ArteUnreachableException]). */
    private class Connection : EventListener() {
        @Volatile var made = false

        // Each new attempt starts from nothing: OkHttp drops a dead connection and dials again.
        override fun dnsStart(call: Call, domainName: String) { made = false }
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { made = false }
        override fun secureConnectStart(call: Call) { made = true }
        override fun connectionAcquired(call: Call, connection: okhttp3.Connection) { made = true }
    }

    override suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val connection = Connection()
        val request = Request.Builder().url(url).header("User-Agent", BROWSER_UA).tag(Connection::class.java, connection).build()
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(if (connection.made) e else ArteUnreachableException(e))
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
        if (!response.isSuccessful || body == null) throw ArteHttpException(response.code)
        val source = body.source()
        // Capped: a body past the limit fails instead of exhausting the heap.
        if (source.request(maxBytes + 1)) throw IOException("Response body over $maxBytes bytes")
        return source.readUtf8()
    }

    companion object {
        const val BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        /** The largest answer measured (a collection page) is under 1 MB. */
        const val MAX_BYTES = 4L * 1024 * 1024

        /** Short: Arte is refreshed last, and a down Arte must fail fast. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

package com.replaybox.healthcheck

import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.francetv.FtvHttp
import com.replaybox.provider.francetv.FtvLive
import com.replaybox.provider.francetv.FtvLiveSource
import com.replaybox.provider.m6.M6Channels
import com.replaybox.provider.m6.M6Http
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Http
import com.replaybox.provider.tf1.Tf1LiveChannel
import com.replaybox.provider.tf1.Tf1LiveSource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The Direct in the nightly health-check (SPEC « Santé du Direct »): one result per Chaîne, apart
 * from the Providers. A KO hides the Chaîne in the app, so only a refusal that would also be met in
 * France counts, and a failed call gets a second chance.
 *
 * No account in CI: the Chaînes that need one are only checked to be still listed.
 */
class LiveProbe(
    val channel: LiveChannelId,
    /** The source that carries it: `francetv`, `tf1`, `m6`. */
    val group: String,
    name: String,
    private val chain: suspend (Steps) -> String,
) {
    val label = "Direct — $name"

    /** File name and `HEALTHCHECK_SIMULATE_FAILURE` value: a Provider may have the same id. */
    val id = "live-${channel.value}"

    /** One-line detail of what was resolved. */
    suspend fun run(steps: Steps): String = chain(steps)

    override fun toString(): String = id
}

object LiveProbes {

    val all: List<LiveProbe> by lazy { franceTv() + tf1() + m6() }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(Pace(PACE_MS))
        .build()
    private val clock = ServerClock(elapsed = { System.nanoTime() / 1_000_000 })

    /**
     * Up to the signed URL, like the replay probe: k7 and hdfauth answer a US runner, the CDN
     * refuses it, so the manifest is not asked and nothing here can be a geo-refusal.
     */
    private fun franceTv(): List<LiveProbe> {
        val source = FtvLiveSource("francetv", FtvHttp(client), clock)
        val listed = listedBy(source)
        return FtvLive.CHANNELS.map { known ->
            LiveProbe(known.id, source.groupId, known.name) { steps ->
                flux(steps, known.id, source, listed) { stream ->
                    steps.step("signature") { Manifests.checkFtvSignature(stream.manifestUrl) }
                }
            }
        }
    }

    /** LCI up to its manifest; the account Chaînes up to the listing, where a paid-only one is absent. */
    private fun tf1(): List<LiveProbe> {
        val lci = Tf1LiveChannel(LiveChannelId("lci"), "LCI", 15, "L_LCI")
        val withAccount = listOf(
            Tf1LiveChannel(LiveChannelId("tf1"), "TF1", 1, "L_TF1"),
            Tf1LiveChannel(LiveChannelId("tmc"), "TMC", 10, "L_TMC"),
            Tf1LiveChannel(LiveChannelId("tfx"), "TFX", 11, "L_TFX"),
            Tf1LiveChannel(LiveChannelId("novo19"), "NOVO19", 19, "L_NOVO19"),
            Tf1LiveChannel(LiveChannelId("tf1-series-films"), "TF1 Séries Films", 20, "L_TF1-SERIES-FILMS"),
            Tf1LiveChannel(LiveChannelId("l-equipe"), "L'Équipe", 21, "L_L-EQUIPE"),
        )
        val source = Tf1LiveSource("tf1", Tf1Http(client), clock) { withAccount + lci }
        val listed = listedBy(source)
        return withAccount.map { known ->
            LiveProbe(known.id, source.groupId, known.name) { steps -> listing(steps, known.id, listed) }
        } + LiveProbe(lci.id, source.groupId, lci.name) { steps ->
            flux(steps, lci.id, source, listed) { stream ->
                steps.step("manifest") { retried { Manifests.checkDash(stream.manifestUrl) } }
            }
        }
    }

    /** Up to the listing, with an asset: a paid Chaîne (Paris Première) is listed without any. */
    private fun m6(): List<LiveProbe> {
        val http = M6Http(client)
        // Our id to the API's code, which is case-sensitive.
        val codes = mapOf("m6" to "M6", "w9" to "W9", "gulli" to "gulli", "6ter" to "6T")
        val listed = Once {
            val path = "/services/m6replay/live?channel=${codes.values.joinToString(",")}" +
                "&with=service_display_images,nextdiffusion,extra_data"
            m6Listed(http.get(path).body, codes)
        }
        return M6Channels.GROUP.filter { it.id in codes }.map { known ->
            val channel = LiveChannelId(known.id)
            LiveProbe(channel, "m6", known.name) { steps -> listing(steps, channel, listed) }
        }
    }

    internal fun m6Listed(body: String, codes: Map<String, String>): Set<LiveChannelId> {
        val root = Json.parseToJsonElement(body) as? JsonObject ?: error("live response is not an object")
        return codes.filterValues { code ->
            (root[code] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any { item ->
                ((item["live"] as? JsonObject)?.get("assets") as? JsonArray).orEmpty().isNotEmpty()
            }
        }.keys.map(::LiveChannelId).toSet()
    }

    internal fun listedBy(source: LiveSource) = Once { source.liveChannels().map { it.id }.toSet() }

    /** One listing for every Chaîne of its source, each reporting on itself. */
    internal suspend fun listing(steps: Steps, channel: LiveChannelId, listed: Once<Set<LiveChannelId>>): String {
        steps.step("liveChannels") { check(channel in listed.get()) { "no longer listed" } }
        return "listed"
    }

    /** `liveChannels` then `liveStream`, as the app does, then [check] on the Flux. */
    internal suspend fun flux(
        steps: Steps,
        channel: LiveChannelId,
        source: LiveSource,
        listed: Once<Set<LiveChannelId>>,
        check: suspend (Stream) -> Unit,
    ): String {
        listing(steps, channel, listed)
        val stream = steps.step("liveStream") {
            try {
                retried { source.liveStream(channel) }
            } catch (refusal: StreamResolutionException) {
                if (refusal.geoBlocked) null else throw refusal
            }
        } ?: return GEO_REFUSED
        try {
            check(stream)
        } catch (failure: StepFailed) {
            // The CDN's way to refuse a country, and the runner is in the US.
            if ((failure.cause as? ManifestHttpException)?.code in GEO_CODES) return GEO_REFUSED
            throw failure
        }
        return "→ ${Manifests.host(stream.manifestUrl)}"
    }

    private val GEO_CODES = setOf(403, 451)
    const val GEO_REFUSED = "refused to this country, the API answers"
    private const val PACE_MS = 1_000L
}

/** One read for several probes, its failure included: a broken listing is not asked again for each Chaîne. */
internal class Once<T>(private val read: suspend () -> T) {
    private var result: Result<T>? = null

    suspend fun get(): T = (result ?: runCatching { retried(read) }.also { result = it }).getOrThrow()
}

/** A second try after a pause: a passing network error must not hide a Chaîne for a day. */
internal suspend fun <T> retried(block: suspend () -> T): T = try {
    block()
} catch (_: Exception) {
    delay(RETRY_AFTER_MS)
    block()
}

private const val RETRY_AFTER_MS = 5_000L

/** At most one request per [everyMs], redirects aside. */
private class Pace(private val everyMs: Long) : Interceptor {
    private var last = 0L

    @Synchronized
    override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
        val wait = last + everyMs - System.nanoTime() / 1_000_000
        if (last != 0L && wait > 0) Thread.sleep(wait)
        last = System.nanoTime() / 1_000_000
        return chain.proceed(chain.request())
    }
}

/**
 * Error text fit for a public file: one line, URLs cut to their host, no signature. An exception may
 * quote the URL it failed on or a piece of the answer it could not read, signed URL included.
 */
internal fun publicError(message: String?): String = message.orEmpty().lineSequence().first()
    .replace(Regex("""(https?://[^/\s"']+)[^\s"']*"""), "$1/…")
    .replace(Regex("""[\w~=*%+-]{32,}"""), "…")
    .take(200)

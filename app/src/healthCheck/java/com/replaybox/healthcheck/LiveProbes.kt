package com.replaybox.healthcheck

import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.francetv.FtvHttp
import com.replaybox.provider.francetv.FtvLive
import com.replaybox.provider.francetv.FtvLiveSource
import com.replaybox.provider.francetv.FtvRegions
import com.replaybox.provider.m6.M6Http
import com.replaybox.provider.m6.M6Live
import com.replaybox.provider.rmc.RmcHttp
import com.replaybox.provider.rmc.RmcLive
import com.replaybox.provider.rmc.RmcLiveSource
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Http
import com.replaybox.provider.tf1.Tf1Live
import com.replaybox.provider.tf1.Tf1LiveSource
import kotlinx.coroutines.delay
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The Direct in the nightly health-check (SPEC « Santé du Direct »): one result per Chaîne, apart
 * from the Providers. A KO may hide the Chaîne in the app, so a refusal by country is [NotChecked]
 * rather than a KO, and a failed call gets a second chance.
 *
 * No account in CI: the Chaînes that need one are only checked to be still listed.
 */
class LiveProbe(
    val channel: LiveChannelId,
    /** The source that carries it: `francetv`, `tf1`, `m6`, `rmc`. */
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

    val all: List<LiveProbe> by lazy { franceTv() + tf1() + m6() + rmc() }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(Pace(PACE_MS))
        .build()
    private val clock = ServerClock(elapsed = { System.nanoTime() / 1_000_000 })

    /**
     * Up to the signed URL, like the replay probe: there k7 and hdfauth answer a US runner while the
     * CDN refuses it, so the manifest is not asked. Not measured in live from the US. The local
     * antennas are in no list of France TV's: their Flux alone is asked.
     */
    private fun franceTv(): List<LiveProbe> {
        val source = FtvLiveSource("francetv", FtvHttp(client), clock)
        val listed = listedBy(source)
        val national = FtvLive.CHANNELS.map { known ->
            LiveProbe(known.id, source.groupId, known.name) { steps ->
                flux(steps, known.id, source, listed) { stream -> ftvSignature(steps, stream) }
            }
        }
        val local = (FtvRegions.FRANCE_3 + FtvRegions.LA_1ERE).map { antenna ->
            LiveProbe(antenna.id, source.groupId, antenna.name) { steps ->
                resolved(steps, antenna.id, source) { stream -> ftvSignature(steps, stream) }
            }
        }
        return national + local
    }

    private suspend fun ftvSignature(steps: Steps, stream: Stream) {
        steps.step("signature") { Manifests.checkFtvSignature(stream.manifestUrl) }
    }

    /**
     * LCI up to its manifest; the account Chaînes up to the listing, where a paid-only one is absent.
     */
    private fun tf1(): List<LiveProbe> {
        val source = Tf1LiveSource("tf1", Tf1Http(client), clock) { Tf1Live.channels(signedIn = true) }
        val listed = listedBy(source)
        return Tf1Live.channels(signedIn = true).map { known ->
            LiveProbe(known.id, source.groupId, known.name) { steps ->
                if (known.needsAccount) {
                    listing(steps, known.id, listed)
                } else {
                    flux(steps, known.id, source, listed) { stream ->
                        steps.step("manifest") { retried { Manifests.checkDash(stream.manifestUrl, client) } }
                    }
                }
            }
        }
    }

    /**
     * Up to the listing, which only keeps a Chaîne with a Flux the app can play. Read without
     * [com.replaybox.provider.m6.M6LiveSource]: it lists nothing without an account.
     */
    private fun m6(): List<LiveProbe> {
        val http = M6Http(client)
        val listed = Once {
            val body = http.get(M6Http.livePath(M6Live.CHANNELS.map { it.code })).body
            M6Live.channels(body).map { it.id }.toSet()
        }
        return M6Live.CHANNELS.map { known ->
            LiveProbe(known.id, "m6", known.name) { steps -> listing(steps, known.id, listed) }
        }
    }

    /**
     * BFM TV up to its public manifest; the account Chaînes up to the timetable, read without
     * [RmcLiveSource], which leaves them out without an account.
     */
    private fun rmc(): List<LiveProbe> {
        val http = RmcHttp(client)
        val source = RmcLiveSource("rmc", http, signedIn = { false }, token = { null }, now = clock::now)
        val listed = Once { RmcLive.channels(http.timetable(), clock.now()).map { it.id }.toSet() }
        return RmcLive.CHANNELS.map { known ->
            LiveProbe(known.id, source.groupId, known.name) { steps ->
                if (known.id in RmcLive.ACCOUNT_IDS) {
                    listing(steps, known.id, listed)
                } else {
                    flux(steps, known.id, source, listed) { stream ->
                        steps.step("manifest") { retried { Manifests.checkHls(stream.manifestUrl, client) } }
                    }
                }
            }
        }
    }

    internal fun listedBy(source: LiveSource) = Once { source.liveChannels().map { it.id }.toSet() }

    /** One listing for every Chaîne of its source, each reporting on itself. */
    internal suspend fun listing(steps: Steps, channel: LiveChannelId, listed: Once<Set<LiveChannelId>>): String {
        steps.step("liveChannels") { check(channel in listed.get()) { "no longer listed" } }
        return "listed"
    }

    /** `liveChannels`, then [resolved], as the app does. */
    internal suspend fun flux(
        steps: Steps,
        channel: LiveChannelId,
        source: LiveSource,
        listed: Once<Set<LiveChannelId>>,
        check: suspend (Stream) -> Unit,
    ): String {
        listing(steps, channel, listed)
        return resolved(steps, channel, source, check)
    }

    /** `liveStream`, then [check] on the Flux. [NotChecked] when refused by country. */
    private suspend fun resolved(
        steps: Steps,
        channel: LiveChannelId,
        source: LiveSource,
        check: suspend (Stream) -> Unit,
    ): String {
        val stream = steps.step("liveStream") {
            try {
                retried { source.liveStream(channel) }
            } catch (refusal: StreamResolutionException) {
                if (refusal.geoBlocked) null else throw refusal
            } catch (refusal: ContentUnavailableException) {
                if (refusal.reason == ContentUnavailableException.Reason.GEOBLOCKED) null else throw refusal
            }
        } ?: throw NotChecked(GEO_REFUSED)
        try {
            check(stream)
        } catch (failure: StepFailed) {
            // The CDN's way to refuse a country, and the runner is in the US.
            if ((failure.cause as? ManifestHttpException)?.code in GEO_CODES) throw NotChecked(GEO_REFUSED)
            throw failure
        }
        return "→ ${Manifests.host(stream.manifestUrl)}"
    }

    private val GEO_CODES = setOf(403, 451)
    private const val GEO_REFUSED = "refused to this country, the API answers"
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
private const val PACE_MS = 1_000L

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

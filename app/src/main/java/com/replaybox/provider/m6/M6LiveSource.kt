package com.replaybox.provider.m6

import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.LiveReplay
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.UnknownLiveChannelException
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Parsers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A Chaîne of M6+'s Direct: [code] is the middleware's, case-sensitive. */
data class M6LiveChannel(val id: LiveChannelId, val name: String, val number: Int, val code: String)

/**
 * The Direct of M6+ (SPEC « Direct M6+ »): every Flux is Widevine and its licence needs the account,
 * so without one ([signedIn]) no Chaîne is listed and nothing is asked. The listing itself is
 * anonymous: a refused account leaves the Chaînes there.
 *
 * [upfrontToken] (M6Auth.liveUpfrontToken) is called for each Flux and its answer never kept.
 */
class M6LiveSource(
    override val groupId: String,
    private val http: M6Http,
    private val signedIn: suspend () -> Boolean,
    private val upfrontToken: suspend (contentId: String) -> String,
) : LiveSource {

    override val directory: List<LiveChannel> = M6Live.CHANNELS.map { LiveChannel(it.id, it.name, it.number, logoUrl = null, now = null) }

    override suspend fun liveChannels(): List<LiveChannel> {
        if (!signedIn()) return emptyList()
        val listed = M6Live.channels(http.get(M6Http.livePath(M6Live.CHANNELS.map { it.code })).body)
        // Signed out while M6+ was answering.
        return if (signedIn()) listed else emptyList()
    }

    override suspend fun offers(channel: LiveChannelId): Boolean = signedIn()

    override suspend fun liveStream(channel: LiveChannelId): Stream {
        val known = M6Live.CHANNELS.firstOrNull { it.id == channel }
            ?: throw UnknownLiveChannelException(channel)
        if (!signedIn()) throw AccountException(AccountFailure.NOT_SIGNED_IN, "M6+ account not signed in")
        val manifest = M6Live.manifest(http.get(M6Http.livePath(listOf(known.code))).body, known)
        return Stream(
            manifestUrl = manifest,
            type = StreamType.DASH,
            licenseUrl = M6Provider.LICENSE_URL,
            licenseHeaders = mapOf(M6Provider.LICENSE_TOKEN_HEADER to upfrontToken("dashcenc_${known.code}")),
            licenseResponseField = M6Provider.LICENSE_RESPONSE_FIELD,
        )
    }
}

object M6Live {

    /** Numbers of the TNT: no API gives them. Paris Première and Téva belong to the paid offer. */
    val CHANNELS = listOf(
        M6LiveChannel(LiveChannelId("m6"), "M6", 6, "M6"),
        M6LiveChannel(LiveChannelId("w9"), "W9", 9, "W9"),
        M6LiveChannel(LiveChannelId("gulli"), "Gulli", 12, "gulli"),
        M6LiveChannel(LiveChannelId("6ter"), "6ter", 22, "6T"),
    )

    /** What a sign-out takes away. */
    val ACCOUNT_IDS: Set<LiveChannelId> = CHANNELS.map { it.id }.toSet()

    /** `noyo*` assets sit behind a host that does not resolve, `*_hlsfp_*` ones are FairPlay. */
    private const val DASH_ASSET = "delta_dashcenc_h264"

    private const val ANY_SERVICE = "live"

    private val json = Json { ignoreUnknownKeys = true }

    /** The Chaînes that have a Flux this app can play, with what is on air. */
    internal fun channels(body: String): List<LiveChannel> {
        val root = json.parseToJsonElement(body)
        val items = CHANNELS.mapNotNull { channel -> item(root, channel)?.let { channel to it } }
        if (items.isEmpty()) throw M6HttpException(200, "live response has no known Chaîne")
        val playable = items.filter { (_, item) -> manifestUrl(item) != null }
        // Every Flux gone at once is a change of the API, not four Chaînes that stopped.
        if (playable.isEmpty()) throw M6HttpException(200, "live response has no $DASH_ASSET asset")
        return playable.map { (channel, item) ->
            LiveChannel(channel.id, channel.name, channel.number, logo(item), programme(item))
        }
    }

    /** The manifest of [channel], `hd` first. Its URL is not signed: the CDN signs on redirect. */
    internal fun manifest(body: String, channel: M6LiveChannel): String =
        item(json.parseToJsonElement(body), channel)?.let(::manifestUrl) ?: throw StreamResolutionException(
            Tf1Parsers.Delivery.Failure(null, null, "No live DASH asset for ${channel.name}", false, false),
        )

    /** `{"M6": [{…}], "W9": [{…}]}`: one item per Chaîne, the programme on air with its Flux. */
    private fun item(root: JsonElement, channel: M6LiveChannel): JsonObject? =
        M6Parsers.objects(M6Parsers.get(root, channel.code)).firstOrNull()

    private fun manifestUrl(item: JsonObject): String? {
        val assets = M6Parsers.objects(M6Parsers.get(item, "live", "assets"))
            .filter { M6Parsers.str(it, "type") == DASH_ASSET && !M6Parsers.str(it, "full_physical_path").isNullOrBlank() }
        val best = assets.firstOrNull { M6Parsers.str(it, "video_quality") == "hd" } ?: assets.firstOrNull()
        return best?.let { M6Parsers.str(it, "full_physical_path") }
    }

    /** Gulli has none: its name stands in. */
    private fun logo(item: JsonObject): String? =
        M6Parsers.imageUrl(M6Parsers.objects(M6Parsers.get(item, "service_display", "images")), "logo")

    /** Null when the title or a time is missing. Times are Paris wall-clock times. */
    private fun programme(item: JsonObject): LiveProgramme? {
        val title = text(item, "program", "title") ?: text(item, "title") ?: return null
        val startAt = instant(item, "diffusion_start_date") ?: return null
        val endAt = instant(item, "diffusion_end_date") ?: return null
        // An Épisode without a title of its own ends on its separator: « S1 E8 - ».
        val subtitle = text(item, "subtitle")?.removeSuffix("-")?.trim()?.takeIf { it.isNotEmpty() && it != title }
        val image = M6Parsers.get(item, "display_image") as? JsonObject
        return LiveProgramme(title, subtitle, startAt, endAt, image?.let { M6Parsers.imageUrl(listOf(it), "vignette") }, replay(item))
    }

    /**
     * The Programme alone: `video_id` is almost always null on air, so its Épisode is told by its
     * broadcast time. A slot without a `type` never becomes a video. The service in this id is a
     * placeholder (M6Provider.isSameShow).
     */
    private fun replay(item: JsonObject): LiveReplay? {
        val programId = text(item, "program", "id") ?: return null
        val show = ShowId(M6Parsers.ID_PREFIX + ANY_SERVICE + M6Parsers.SEPARATOR + programId)
        return LiveReplay(show, hasEpisode = text(item, "type") == "vi")
    }

    private fun text(item: JsonObject, vararg path: String): String? =
        M6Parsers.str(item, *path)?.trim()?.takeIf { it.isNotEmpty() }

    private fun instant(item: JsonObject, key: String): Long? =
        M6Parsers.str(item, key)?.let(M6Parsers::parisInstant)?.toEpochMilli()
}

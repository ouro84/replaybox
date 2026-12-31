package com.replaybox.provider.tf1

import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.LiveReplay
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.api.UnknownLiveChannelException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * A Chaîne of TF1+'s Direct: [streamId] is its mediainfo id (`L_…`). [needsAccount]: its Flux is
 * refused without a TF1+ account; the listing gives its programme all the same.
 */
data class Tf1LiveChannel(
    val id: LiveChannelId,
    val name: String,
    val number: Int,
    val streamId: String,
    val needsAccount: Boolean = false,
)

/**
 * The Direct of TF1+ (SPEC « Direct TF1+ »). [channels] is read on each call, so the Chaînes that need
 * the account come and go with it. [token] is the account's (Tf1Auth.token), asked only for them.
 *
 * A refused Flux (HTTP 200 with `delivery.code` 403) is a [StreamResolutionException]; when the
 * account is what TF1+ refuses, even with a new token, it is an [AccountException].
 */
class Tf1LiveSource(
    override val groupId: String,
    private val http: Tf1Http,
    private val clock: ServerClock,
    private val token: suspend (refused: String?) -> String? = { null },
    private val channels: suspend () -> List<Tf1LiveChannel> = { Tf1Live.channels(signedIn = false) },
) : LiveSource {

    override val directory: List<LiveChannel> =
        Tf1Live.channels(signedIn = true).map { LiveChannel(it.id, it.name, it.number, logoUrl = null, now = null) }

    override suspend fun liveChannels(): List<LiveChannel> =
        Tf1Live.channels(http.lives(clock::answered), channels(), clock.now())

    override suspend fun offers(channel: LiveChannelId): Boolean = channels().any { it.id == channel }

    override suspend fun liveStream(channel: LiveChannelId): Stream {
        val known = channels().firstOrNull { it.id == channel }
            ?: throw if (channel in Tf1Live.ACCOUNT_IDS) notSignedIn() else UnknownLiveChannelException(channel)
        val delivery = if (known.needsAccount) signedInDelivery(known.streamId) else Tf1Parsers.delivery(http.mediainfo(known.streamId))
        return Tf1Parsers.streamFrom(delivery)
    }

    /** With the kept token, then once with a new one when TF1+ refuses it. */
    private suspend fun signedInDelivery(streamId: String): Tf1Parsers.Delivery {
        val kept = token(null) ?: throw notSignedIn()
        val first = ask(streamId, kept)
        if (!first.refused) return first.delivery()
        val renewed = token(kept) ?: throw notSignedIn()
        // Too young to renew: the same token would get the same answer.
        return if (renewed == kept) first.delivery() else ask(streamId, renewed).delivery()
    }

    private fun notSignedIn() = AccountException(AccountFailure.NOT_SIGNED_IN, "TF1+ account not signed in")

    private suspend fun ask(streamId: String, bearer: String): Answer = try {
        Answer(Tf1Parsers.delivery(http.mediainfo(streamId, bearer)), httpCode = null)
    } catch (error: Tf1HttpException) {
        if (error.code != 401 && error.code != 403) throw error
        Answer(null, error.code)
    }

    /** What mediainfo said to a token: a delivery, or the HTTP status that refused it. */
    private class Answer(private val delivery: Tf1Parsers.Delivery?, private val httpCode: Int?) {
        /** The permission is what TF1+ refuses, not the content: `DELIVERY_ERROR` is no matter of token. */
        private val denied = (delivery as? Tf1Parsers.Delivery.Failure)?.errorCode == "PERMISSION_DENIED"
        val refused: Boolean get() = delivery == null || denied

        fun delivery(): Tf1Parsers.Delivery {
            if (delivery == null) {
                throw AccountException(AccountFailure.REJECTED, "TF1+ refused the account (HTTP $httpCode)", httpCode.toString())
            }
            if (denied) throw AccountException(AccountFailure.NOT_ALLOWED, "TF1+ gives this account no access", "PERMISSION_DENIED")
            return delivery
        }
    }
}

object Tf1Live {

    /** Numbers of the TNT: no API gives them. */
    private val ALL = listOf(
        Tf1LiveChannel(LiveChannelId("tf1"), "TF1", 1, "L_TF1", needsAccount = true),
        Tf1LiveChannel(LiveChannelId("tmc"), "TMC", 10, "L_TMC", needsAccount = true),
        Tf1LiveChannel(LiveChannelId("tfx"), "TFX", 11, "L_TFX", needsAccount = true),
        Tf1LiveChannel(LiveChannelId("lci"), "LCI", 15, "L_LCI"),
        Tf1LiveChannel(LiveChannelId("novo19"), "NOVO19", 19, "L_NOVO19", needsAccount = true),
        Tf1LiveChannel(LiveChannelId("tf1-series-films"), "TF1 Séries Films", 20, "L_TF1-SERIES-FILMS", needsAccount = true),
        Tf1LiveChannel(LiveChannelId("l-equipe"), "L'Équipe", 21, "L_L-EQUIPE", needsAccount = true),
    )

    /** What a sign-out takes away. */
    val ACCOUNT_IDS: Set<LiveChannelId> = ALL.filter { it.needsAccount }.map { it.id }.toSet()

    fun channels(signedIn: Boolean): List<Tf1LiveChannel> = ALL.filter { signedIn || !it.needsAccount }

    /** The [known] Chaînes that TF1+ lists and does not reserve for its paid offer. */
    internal fun channels(root: JsonObject, known: List<Tf1LiveChannel>, at: Long): List<LiveChannel> {
        val items = Tf1Json.objects(Tf1Json.array(root, "data", "sliderOfLives", "items"))
        if (items.isEmpty()) throw Tf1HttpException("lives response has no items")
        val byStreamId = items.mapNotNull { Tf1Json.obj(it, "live", "channel") }
            .associateBy { Tf1Json.str(it, "live", "streamId") }
        return known.mapNotNull { channel ->
            val listed = byStreamId[channel.streamId] ?: return@mapNotNull null
            if (paidOnly(listed)) return@mapNotNull null
            val logo = image(Tf1Json.obj(listed, "live", "channel", "decoration", "logo"))
            LiveChannel(channel.id, channel.name, channel.number, logo, current(listed, at))
        }
    }

    /** `live.rights` without the free offer's right: the paid one alone (`MAX`). */
    private fun paidOnly(channel: JsonObject): Boolean {
        val rights = Tf1Json.array(channel, "live", "rights")?.map { (it as? JsonPrimitive)?.content }.orEmpty()
        return rights.isNotEmpty() && Tf1Parsers.FREE_RIGHT !in rights
    }

    /** `now`, or `next` once `now` is over: the answer is cached 60 s and the two may overlap. */
    private fun current(channel: JsonObject, at: Long): LiveProgramme? {
        val now = programme(Tf1Json.obj(channel, "now"))
        if (now != null && at < now.endAt) return now
        return programme(Tf1Json.obj(channel, "next"))?.takeIf { it.startAt <= at } ?: now
    }

    /** `title` is the Épisode and may be empty; `programLabel` is the Programme, empty for partners. */
    private fun programme(slot: JsonObject?): LiveProgramme? {
        val startAt = instant(slot, "startAt") ?: return null
        val endAt = instant(slot, "endAt") ?: return null
        val episode = text(slot, "title")
        val title = text(slot, "decoration", "programLabel") ?: episode ?: return null
        val image = image(Tf1Json.obj(slot, "decoration", "thumbnailLarge"))
        // The slot's own `id` is no video's: only its broadcast time tells the Épisode.
        val replay = text(slot, "program", "slug")?.let { LiveReplay(ShowId(it)) }
        return LiveProgramme(title, episode?.takeIf { it != title }, startAt, endAt, image, replay)
    }

    private fun text(slot: JsonObject?, vararg path: String): String? =
        Tf1Json.str(slot, *path)?.trim()?.takeUnless { it.isEmpty() || it == "null" }

    private fun instant(slot: JsonObject?, key: String): Long? = try {
        Tf1Json.str(slot, key)?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
    } catch (_: DateTimeParseException) {
        null
    }

    /** The densest PNG or JPEG; the same images also come in WebP, and in AVIF (Android 12 and later only). */
    private fun image(decoration: JsonObject?): String? =
        Tf1Json.objects(Tf1Json.array(decoration, "sourcesWithScales"))
            .filter { Tf1Json.str(it, "type") in setOf("png", "jpg", "jpeg") }
            .maxByOrNull { Tf1Json.int(it, "scale") ?: 0 }
            ?.let { Tf1Json.str(it, "url") }
}

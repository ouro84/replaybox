package com.replaybox.provider.tf1

import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.ServerClock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** A Chaîne of TF1+'s Direct: [streamId] is its mediainfo id (`L_…`). */
data class Tf1LiveChannel(val id: LiveChannelId, val name: String, val number: Int, val streamId: String)

/**
 * The Direct of TF1+ (SPEC « Direct TF1+ »). [channels] is read on each call, so Chaînes that need
 * the account can come and go with it; only LCI plays without one. A refused Flux (HTTP 200 with
 * `delivery.code` 403) is a [StreamResolutionException].
 */
class Tf1LiveSource(
    override val groupId: String,
    private val http: Tf1Http,
    private val clock: ServerClock,
    private val channels: () -> List<Tf1LiveChannel> = { Tf1Live.WITHOUT_ACCOUNT },
) : LiveSource {

    override suspend fun liveChannels(): List<LiveChannel> =
        Tf1Live.channels(http.lives(clock::answered), channels(), clock.now())

    override suspend fun liveStream(channel: LiveChannelId): Stream {
        val known = channels().firstOrNull { it.id == channel }
            ?: throw IllegalArgumentException("Not a TF1+ live Chaîne: ${channel.value}")
        return Tf1Parsers.streamFrom(Tf1Parsers.delivery(http.mediainfo(known.streamId)))
    }
}

object Tf1Live {

    val WITHOUT_ACCOUNT = listOf(Tf1LiveChannel(LiveChannelId("lci"), "LCI", 15, "L_LCI"))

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
        return LiveProgramme(title, episode?.takeIf { it != title }, startAt, endAt, image)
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

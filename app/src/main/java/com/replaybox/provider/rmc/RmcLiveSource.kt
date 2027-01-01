package com.replaybox.provider.rmc

import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.UnknownLiveChannelException
import com.replaybox.provider.m6.M6Parsers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import java.time.OffsetDateTime

/** A Chaîne of RMC/BFM: [code] is RMC+'s. */
data class RmcLiveChannel(
    val id: LiveChannelId,
    val name: String,
    val number: Int,
    val code: String,
    /** The address the broadcaster gives to everyone, for a Chaîne that needs no account. */
    val publicManifest: String? = null,
)

/**
 * The Direct of RMC/BFM (SPEC « Direct RMC/BFM »). BFM TV plays for everyone, in 540p, and in up to
 * 1080p with an RMC+ account; the three others need it. The timetable is anonymous: a refused account
 * leaves the Chaînes there.
 */
class RmcLiveSource(
    override val groupId: String,
    private val http: RmcHttp,
    private val signedIn: suspend () -> Boolean,
    /** RmcAuth.token: null without an account. */
    private val token: suspend (refused: String?) -> String?,
    private val now: () -> Long,
) : LiveSource {

    override val directory: List<LiveChannel> = RmcLive.CHANNELS.map { LiveChannel(it.id, it.name, it.number, logoUrl = null, now = null) }

    override suspend fun liveChannels(): List<LiveChannel> {
        val listed = RmcLive.channels(http.timetable(), now())
        // Read last: someone may sign out while RMC+ answers.
        return if (hasAccount()) listed else listed.filter { it.id !in RmcLive.ACCOUNT_IDS }
    }

    override suspend fun offers(channel: LiveChannelId): Boolean = channel !in RmcLive.ACCOUNT_IDS || hasAccount()

    override suspend fun liveStream(channel: LiveChannelId): Stream {
        val known = RmcLive.CHANNELS.firstOrNull { it.id == channel } ?: throw UnknownLiveChannelException(channel)
        val everyone = known.publicManifest?.let { Stream(it, StreamType.HLS) } ?: return accountStream(known)
        if (!hasAccount()) return everyone
        // The account only makes this one sharper: neither its failure nor its slowness counts.
        val sharper = try {
            withTimeoutOrNull(SHARPER_WITHIN_MS) { accountStream(known) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        return sharper ?: everyone
    }

    /** An account that cannot be read (the encrypted store) is none: BFM TV needs nothing of it. */
    private suspend fun hasAccount(): Boolean = try {
        signedIn()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }

    /** A new answer for each Flux. */
    private suspend fun accountStream(known: RmcLiveChannel): Stream =
        RmcPlayer.withToken(token, known.name) { RmcLive.stream(http.player(known.code, it), known) }

    private companion object {
        /** Sign-in and answer together. A sign-in cut short goes on, for the next time. */
        const val SHARPER_WITHIN_MS = 5_000L
    }
}

object RmcLive {

    /** Numbers of the TNT: RMC+ gives none. */
    val CHANNELS = listOf(
        RmcLiveChannel(
            LiveChannelId("bfm-tv"), "BFM TV", 13, "bfmtv",
            publicManifest = "https://live-cdn-stream-euw1.bfmtv.bct.nextradiotv.com/master.m3u8",
        ),
        RmcLiveChannel(LiveChannelId("rmc-story"), "RMC Story", 23, "rmc_story"),
        RmcLiveChannel(LiveChannelId("rmc-decouverte"), "RMC Découverte", 24, "rmc_decouverte"),
        RmcLiveChannel(LiveChannelId("rmc-life"), "RMC Life", 25, "rmc_life"),
    )

    /** What a sign-out takes away. */
    val ACCOUNT_IDS: Set<LiveChannelId> = CHANNELS.filter { it.publicManifest == null }.map { it.id }.toSet()

    /** The Chaînes of the timetable, each with what is on air at [now]. */
    internal fun channels(body: String, now: Long): List<LiveChannel> {
        val rows = M6Parsers.objects(M6Parsers.get(RmcPlayer.parse(body), "sections"))
            .filter { M6Parsers.str(it, "type") == "epg" }
            .flatMap { M6Parsers.objects(M6Parsers.get(it, "items")) }
            .associateBy { M6Parsers.str(it, "id_chaine") }
        val listed = CHANNELS.mapNotNull { channel ->
            val row = rows[channel.code] ?: return@mapNotNull null
            val onAir = M6Parsers.objects(M6Parsers.get(row, "items")).mapNotNull(::programme).firstOrNull { now in it.startAt until it.endAt }
            LiveChannel(channel.id, channel.name, channel.number, M6Parsers.str(row, "header", "foreground_image", "url"), onAir)
        }
        if (listed.isEmpty()) throw RmcHttpException(200, "timetable has no known Chaîne")
        return listed
    }

    /** The Flux of a player answer, null when it has no `video`. */
    internal fun stream(body: String, channel: RmcLiveChannel): Stream? =
        RmcPlayer.stream(RmcPlayer.parse(body), channel.name, StreamType.HLS)

    /** Null when the title or a time is missing. */
    private fun programme(item: JsonElement): LiveProgramme? {
        val title = M6Parsers.str(item, "titre")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val startAt = instant(item, "debut_programme") ?: return null
        val endAt = instant(item, "fin_programme") ?: return null
        return LiveProgramme(title, subtitle = null, startAt, endAt, M6Parsers.str(item, "programme_image", "url"))
    }

    private fun instant(item: JsonElement, key: String): Long? =
        M6Parsers.str(item, key)?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
}

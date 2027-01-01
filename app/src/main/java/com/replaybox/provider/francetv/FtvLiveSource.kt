package com.replaybox.provider.francetv

import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import com.replaybox.core.model.LiveReplay
import com.replaybox.core.model.Stream
import com.replaybox.core.profile.RegionChoice
import com.replaybox.provider.api.LiveSource
import com.replaybox.provider.api.ServerClock
import com.replaybox.provider.api.UnknownLiveChannelException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The Direct of France TV, anonymous (SPEC « Direct France TV »): its own Chaînes and those of its
 * partners Arte, LCP-Public Sénat, TV5MONDE and France 24, then the antennas of [choice], which France
 * TV's own list never has. The Flux goes through k7 and hdfauth as in replay.
 */
class FtvLiveSource(
    override val groupId: String,
    private val http: FtvHttp,
    private val clock: ServerClock,
    /** The current Profile's, right once [choiceReady] has returned. */
    private val choice: () -> RegionChoice = { RegionChoice() },
    private val choiceReady: suspend () -> Unit = {},
    /** The logo of a local page, once its replay listing gave it. */
    private val localLogo: (page: String) -> String? = { null },
    /** How long the listing waits for France TV to say whether it broadcasts the territory here. */
    private val territoryWithinMs: Long = 3_000,
) : LiveSource {

    private val flux = FtvFluxResolver(http)

    private val national = FtvLive.CHANNELS.map { LiveChannel(it.id, it.name, it.number, logoUrl = null, now = null) }

    override val directory: List<LiveChannel> get() = national + FtvRegions.chosen(choice()).map { local(it, logoUrl = null) }

    override suspend fun liveChannels(): List<LiveChannel> {
        val channels = FtvLive.channels(http.directs(clock::answered))
        choiceReady()
        val chosen = choice()
        val here = listOfNotNull(FtvRegions.region(chosen), FtvRegions.territory(chosen)?.takeIf { broadcastHere(it) })
        return channels + here.map { local(it, localLogo(it.page)) }
    }

    /** Only a refusal leaves a territory out: no answer, or a late one, says nothing of the rights. */
    private suspend fun broadcastHere(territory: FtvRegions.Antenna): Boolean = try {
        http.k7(territory.siId, territoryWithinMs)
        true
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        (error as? FtvHttpException)?.refusedHere != true
    }

    override suspend fun offers(channel: LiveChannelId): Boolean {
        val antenna = FtvRegions.of(channel) ?: return true
        choiceReady()
        return antenna in FtvRegions.chosen(choice())
    }

    /** Any antenna plays, chosen or not: the player may hold one while the choice changes. */
    override suspend fun liveStream(channel: LiveChannelId): Stream {
        val siId = FtvLive.CHANNELS.firstOrNull { it.id == channel }?.siId
            ?: FtvRegions.of(channel)?.siId
            ?: throw UnknownLiveChannelException(channel)
        return flux.resolve(siId, unsignedFallback = false)
    }

    private fun local(antenna: FtvRegions.Antenna, logoUrl: String?) = LiveChannel(
        antenna.id,
        antenna.name,
        antenna.number,
        logoUrl,
        now = null,
        place = antenna.place,
        antenna = antenna.label,
    )
}

internal object FtvLive {

    /** [siId] is the Chaîne's own k7 id: a partner's label and path change with what is on air. */
    data class Known(val id: LiveChannelId, val name: String, val number: Int, val siId: String)

    val CHANNELS = listOf(
        Known(LiveChannelId("france-2"), "France 2", 2, "006194ea-117d-4bcf-94a9-153d999c59ae"),
        Known(LiveChannelId("france-3"), "France 3", 3, "29bdf749-7082-4426-a4f3-595cc436aa0d"),
        Known(LiveChannelId("france-4"), "France 4", 4, "9a6a7670-dde9-4264-adbc-55b89558594b"),
        Known(LiveChannelId("france-5"), "France 5", 5, "45007886-f3ff-4b3e-9706-1ef1014c5a60"),
        Known(LiveChannelId("arte"), "Arte", 7, "7e3d129e-9c17-4d49-a25e-5e913ba91e35"),
        Known(LiveChannelId("lcp"), "LCP-Public Sénat", 8, "733d60e7-914f-40ed-b296-0ddbc4b6d414"),
        Known(LiveChannelId("franceinfo"), "franceinfo", 16, "35be22fb-1569-43ff-857c-99bf81defa2e"),
        Known(LiveChannelId("tv5monde"), "TV5MONDE", 26, "c2b61cd9-4923-44e9-820b-b7365734d507"),
        Known(LiveChannelId("france-24"), "France 24", 27, "da9e13f0-42f3-4618-9954-9f5b63e0fe1f"),
    )

    /**
     * The [CHANNELS] on air. The item's own `si_id` is the programme's ([replay]), never the Chaîne's. Finding none
     * of them means that the answer changed, not that France TV went off air: a failure.
     */
    fun channels(root: JsonObject): List<LiveChannel> {
        val items = FtvJson.objects(root["items"])
        if (items.isEmpty()) throw FtvHttpException("directs response has no items")
        val onAir = items.mapNotNull { item ->
            val carrier = FtvJson.obj(item, "channel") ?: FtvJson.obj(item, "partner") ?: return@mapNotNull null
            FtvJson.string(carrier, "si_id")?.let { it to (carrier to item) }
        }.toMap()
        val channels = CHANNELS.mapNotNull { known ->
            val (carrier, item) = onAir[known.siId] ?: return@mapNotNull null
            LiveChannel(known.id, known.name, known.number, logo(carrier), programme(item))
        }
        return channels.ifEmpty { throw FtvHttpException("directs response has none of the known Chaînes") }
    }

    /** The logo of a Chaîne, a partner or a local page. */
    fun logo(owner: JsonObject): String? = image(owner, "logo", LOGO_WIDTH)

    private fun programme(item: JsonObject): LiveProgramme? {
        val startAt = FtvJson.long(item, "broadcast_begin_date") ?: return null
        val endAt = FtvJson.long(item, "broadcast_end_date") ?: return null
        val title = text(item, "program", "label") ?: text(item, "title") ?: return null
        val subtitle = (text(item, "episode_title") ?: text(item, "title"))?.takeIf { it != title }
        return LiveProgramme(title, subtitle, startAt * 1000, endAt * 1000, image(item, "vignette_16x9", IMAGE_WIDTH), replay(item))
    }

    /**
     * The item's `si_id` is the Épisode's own in the replay. A film or a lone documentary has no
     * `program`, hence no page in the app; nor does a partner's programme, which is not France TV's.
     */
    private fun replay(item: JsonObject): LiveReplay? {
        if (FtvJson.obj(item, "channel") == null) return null
        val path = text(item, "program", "program_path") ?: return null
        val episode = text(item, "si_id")?.let { EpisodeId(FtvParsers.ID_PREFIX + it) }
        return LiveReplay(FtvParsers.showIdFromPath(path), episode, hasEpisode = episode != null)
    }

    /** Display text, null when absent or blank. FtvJson.text alone reads a JSON `null` as « null ». */
    private fun text(item: JsonObject, vararg path: String): String? {
        if (FtvJson.string(item, *path).isNullOrBlank()) return null
        return FtvJson.text(item, *path)?.trim()
    }

    /**
     * The widest image of [type] up to [maxWidth], else the narrowest above it. `w:0` is empty. The
     * row shows eight cards at once: the 2500 px originals are of no use there.
     */
    private fun image(owner: JsonObject, type: String, maxWidth: Int): String? {
        val urls = FtvJson.objects(owner["images"]).firstOrNull { FtvJson.str(it, "type") == type }
            ?.let { FtvJson.obj(it, "urls") } ?: return null
        val byWidth = urls.entries.mapNotNull { (key, value) ->
            val width = key.removePrefix("w:").toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            (value as? JsonPrimitive)?.takeIf { it.isString }?.let { width to it.content }
        }.sortedBy { it.first }
        return (byWidth.lastOrNull { it.first <= maxWidth } ?: byWidth.firstOrNull())?.second
    }

    private const val LOGO_WIDTH = 450
    private const val IMAGE_WIDTH = 1024
}

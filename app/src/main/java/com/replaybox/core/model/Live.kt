package com.replaybox.core.model

/** A Chaîne read in Direct (`france-2`, `arte`, `lci`), whichever broadcaster carries it. */
@JvmInline
value class LiveChannelId(val value: String)

/** What is on air: [title] is the Programme, [subtitle] the Épisode when it says more. Epoch ms. */
data class LiveProgramme(
    val title: String,
    val subtitle: String?,
    val startAt: Long,
    val endAt: Long,
    val imageUrl: String?,
    val replay: LiveReplay? = null,
)

/**
 * What is on air in the ids of the replay, as the broadcaster itself gives them: never guessed from
 * a title (SPEC « Du Direct au replay »). [episode] is null when it only names the Programme.
 */
data class LiveReplay(
    val show: ShowId,
    val episode: EpisodeId? = null,
    /** False when the broadcaster says that this programme gets no Épisode. */
    val hasEpisode: Boolean = true,
)

/**
 * A Chaîne in Direct; [number] is its TNT number, or Replaybox's own from 26 up for one that is not on
 * the TNT. [now] is null when the programme is not known.
 */
data class LiveChannel(
    val id: LiveChannelId,
    val name: String,
    val number: Int,
    val logoUrl: String?,
    val now: LiveProgramme?,
    /** Its rank among the Chaînes: a regional antenna sits right after its national Chaîne (3). */
    val place: Int = number,
    /** Set for a regional or overseas antenna, which has no programme guide. */
    val antenna: LiveAntenna? = null,
) {
    /** Whether a missing [now] is worth asking again. */
    val hasGuide: Boolean get() = antenna == null
}

/** A local antenna of [network] (« France 3 », « La 1ère »), known by its short [name] (« Bretagne »). */
data class LiveAntenna(val network: String, val name: String)

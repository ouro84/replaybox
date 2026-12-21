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
)

/** A Chaîne in Direct; [number] is its TNT number, [now] is null when the programme is not known. */
data class LiveChannel(
    val id: LiveChannelId,
    val name: String,
    val number: Int,
    val logoUrl: String?,
    val now: LiveProgramme?,
)

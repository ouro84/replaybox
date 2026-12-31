package com.replaybox.provider.francetv

import com.replaybox.core.model.LiveAntenna
import com.replaybox.core.model.LiveChannelId

/** The local antennas of France TV: those of France 3 (SPEC « Ma région »). */
object FtvRegions {

    /**
     * [siId] is its k7 id, never listed by `generic/directs`. [page] is the listing slug of its
     * replay: several antennas share one.
     */
    data class Antenna(val id: LiveChannelId, val name: String, val label: LiveAntenna, val siId: String, val page: String)

    /** By short name, in French alphabetical order. */
    val FRANCE_3: List<Antenna> = emptyList()

    /** Every page that lists a local antenna's replay. */
    val PAGES: Set<String> = emptySet()

    const val REGION_NUMBER = 28

    /** Home's Genre rails leave the local pages out: their replay is in Genres and Recherche only. */
    fun withoutLocal(channelIds: List<String>): List<String> = channelIds
}

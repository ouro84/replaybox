package com.replaybox.core.profile

import com.replaybox.core.data.ProfileRegionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/** The local antennas a Profile chose, as ids of Chaînes in Direct; null for « Aucune ». */
data class RegionChoice(val region: String? = null, val territory: String? = null)

/** The current Profile's [RegionChoice], with the rules of [ProfileValue]. */
class ProfileRegions(
    dao: ProfileDao,
    currentProfile: StateFlow<Profile>,
    scope: CoroutineScope,
    clock: () -> Long = { System.currentTimeMillis() },
    ready: suspend () -> Unit = {},
) {
    private val stored = ProfileValue(
        empty = RegionChoice(),
        read = { id -> dao.region(id)?.let { RegionChoice(it.region, it.territory) } ?: RegionChoice() },
        write = { id, choice, at -> dao.putRegion(ProfileRegionEntity(id, choice.region, choice.territory, at, at)) },
        currentProfile = currentProfile,
        scope = scope,
        clock = clock,
        ready = ready,
    )

    val choice: StateFlow<RegionChoice> get() = stored.value

    /** Returns once [choice] is the current Profile's, during a switch too. */
    suspend fun awaitLoaded() = stored.awaitLoaded()

    fun update(transform: (RegionChoice) -> RegionChoice) = stored.update(transform)

    /** After a Sync wrote the choice: the Direct and the replay follow. */
    suspend fun reload() = stored.reload()
}

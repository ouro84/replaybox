package com.replaybox.core.profile

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The local antennas a Profile chose, as ids of Chaînes in Direct; null for « Aucune ». */
data class RegionChoice(val region: String? = null, val territory: String? = null)

/** The current Profile's [RegionChoice]. */
class ProfileRegions(
    private val dao: ProfileDao,
    private val currentProfile: StateFlow<Profile>,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ready: suspend () -> Unit = {},
) {
    val choice: StateFlow<RegionChoice> = MutableStateFlow(RegionChoice())

    suspend fun awaitLoaded() = Unit

    fun update(transform: (RegionChoice) -> RegionChoice) = Unit

    suspend fun reload() = Unit
}

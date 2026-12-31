package com.replaybox.core.data

import com.replaybox.core.profile.RegionChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/** The Direct follows the region and the territory of the current Profile. */
class RegionLiveFollower(
    private val choice: StateFlow<RegionChoice>,
    private val catalog: () -> LiveCatalog,
    private val scope: CoroutineScope,
    private val ready: suspend () -> Unit = {},
) {
    fun start() = Unit
}

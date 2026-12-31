package com.replaybox.core.data

import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.profile.RegionChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The Direct follows the region and the territory of the current Profile: on a new choice, a switch
 * of Profile or a Sync, the former antennas leave the list at once and the new ones are asked for, their
 * replay too.
 * Nothing before [ready] returns: the first listing reads the choice itself.
 */
class RegionLiveFollower(
    private val choice: StateFlow<RegionChoice>,
    private val catalog: () -> LiveCatalog,
    private val scope: CoroutineScope,
    private val ready: suspend () -> Unit,
    /** Reads the replay of the new choice. */
    private val replay: suspend (RegionChoice) -> Unit = {},
) {
    fun start() {
        scope.launch {
            ready()
            var shown = choice.value
            choice.collect { next ->
                if (next == shown) return@collect
                val gone = shown.ids() - next.ids()
                shown = next
                catalog().forget(gone)
                // On its own: a slow listing must not keep the next choice waiting.
                scope.launch { catalog().refresh(force = true) }
                // Genres and Recherche have it without a visit to Home.
                scope.launch { replay(next) }
            }
        }
    }

    private fun RegionChoice.ids() = listOfNotNull(region, territory).map(::LiveChannelId).toSet()
}

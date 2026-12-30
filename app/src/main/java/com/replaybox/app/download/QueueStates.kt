package com.replaybox.app.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * How far each Épisode of the queue is: what the last process left on the disk, then every change.
 * Null until the first is read, so that nobody takes a part of the queue for the whole. Main thread.
 */
internal class QueueStates {
    private val state = MutableStateFlow<Map<String, QueueState>?>(null)
    val flow: StateFlow<Map<String, QueueState>?> = state

    /** What changed before [load]; null: gone. */
    private val early = mutableMapOf<String, QueueState?>()

    fun load(known: Map<String, QueueState>) {
        state.value = early.entries.fold(known) { all, (id, change) -> all.with(id, change) }
        early.clear()
    }

    /** [change] null: no longer in the queue. */
    fun set(episodeId: String, change: QueueState?) {
        val all = state.value
        if (all == null) early[episodeId] = change else state.value = all.with(episodeId, change)
    }

    private fun Map<String, QueueState>.with(id: String, change: QueueState?) = if (change == null) this - id else this + (id to change)
}

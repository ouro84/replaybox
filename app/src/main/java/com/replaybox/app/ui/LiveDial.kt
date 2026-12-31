package com.replaybox.app.ui

import com.replaybox.core.data.LiveNumber
import com.replaybox.core.model.LiveChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class LiveDialState(
    val number: Int,
    val more: Boolean = false,
    val channel: LiveChannel? = null,
    val refusal: LiveNumber? = null,
) {
    val typing: Boolean get() = refusal == null
}

class LiveDial(
    private val scope: CoroutineScope,
    private val numbers: Set<Int>,
    private val preview: (Int) -> LiveChannel?,
    private val lookup: suspend (Int) -> LiveNumber,
    private val onTyping: (Boolean) -> Unit = {},
    private val open: (LiveChannel) -> Unit,
) {
    val state: StateFlow<LiveDialState?> = MutableStateFlow(null)
    fun onKey(keyCode: Int, down: Boolean, repeatCount: Int = 0, accepts: Boolean = true): Boolean = false
    fun back(): Boolean = false
    fun clear() = Unit

    companion object {
        const val WAIT_MS = 2_000L
        const val MESSAGE_MS = 5_000L
    }
}

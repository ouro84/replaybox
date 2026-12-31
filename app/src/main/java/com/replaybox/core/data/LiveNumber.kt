package com.replaybox.core.data

import com.replaybox.core.model.LiveChannel

/** What a TNT number typed on the remote leads to (SPEC « Touches numériques »). */
sealed interface LiveNumber {
    /** Listed or not (a known outage): its Flux is worth asking for. */
    data class Open(val channel: LiveChannel) : LiveNumber

    /** [groupId] is the ProviderGroups id of the account that [channel] needs and does not have. */
    data class AccountNeeded(val channel: LiveChannel, val groupId: String) : LiveNumber

    object Unknown : LiveNumber
}

package com.replaybox.provider.rmc

import com.replaybox.provider.arte.Stamp

/** What RMC+ lately refused or failed to give. */
data class RmcLedger(val refused: Stamp? = null)

class InMemoryRmcLedgerStore(@Volatile private var ledger: RmcLedger = RmcLedger()) {
    fun load(): RmcLedger = ledger

    fun save(ledger: RmcLedger) {
        this.ledger = ledger
    }
}

/** Holds nothing back yet. */
class RmcPause(
    private val store: InMemoryRmcLedgerStore = InMemoryRmcLedgerStore(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun clear() = Unit
}

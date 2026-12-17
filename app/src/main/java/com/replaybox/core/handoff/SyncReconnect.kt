package com.replaybox.core.handoff

import com.replaybox.core.google.GoogleAccountState

/** This device's « Reconnecte la Synchro » mark: SharedPreferences in the app, a fake in tests. */
interface SyncReconnectStore {
    /** True once the Synchro was signed in after the handoff: the notice never shows again here. */
    fun syncReconnected(): Boolean

    fun markSyncReconnected()
}

/**
 * Home's « Reconnecte la Synchro » in the new package (SPEC « Transfert local »): the handoff never
 * carries the Google connection (Play services grants it per package), so after it the Synchro is
 * signed out here. Shown while signed out after a finished import ([importedAt]); once signed in
 * after it, the mark is written and the notice is gone for good on this device. Never on an install
 * without handoff, never while the account is read, and not for [GoogleAccountState.NeedsSignIn]:
 * the Sync notice already says it. The caller is the new package only.
 */
class SyncReconnect(
    private val importedAt: () -> Long?,
    private val store: SyncReconnectStore,
) {
    /** Called with each account state; true while the notice shows. Reads prefs: off the main thread. */
    fun update(account: GoogleAccountState?): Boolean {
        if (importedAt() == null || store.syncReconnected()) return false
        return when (account) {
            GoogleAccountState.SignedOut -> true
            is GoogleAccountState.SignedIn -> {
                store.markSyncReconnected()
                false
            }
            is GoogleAccountState.NeedsSignIn, null -> false
        }
    }
}

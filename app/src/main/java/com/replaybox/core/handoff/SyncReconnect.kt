package com.replaybox.core.handoff

import com.replaybox.core.google.GoogleAccountState

/** This device's « Reconnecte la Synchro » marks: SharedPreferences in the app, a fake in tests. */
interface SyncReconnectStore {
    /** True once the Synchro was signed in after the handoff: the notice never shows again here. */
    fun syncReconnected(): Boolean

    fun markSyncReconnected()

    /**
     * True once an import met com.replaybox older than 1.1.1 ([HandoffOutcome.OLD_OUTDATED]): such a
     * household never had the Synchro (it came with 1.1.1), so there is nothing to reconnect.
     */
    fun oldOutdatedSeen(): Boolean

    fun markOldOutdatedSeen()

    /** When the notice was first shown (epoch ms), null until then. */
    fun reconnectFirstShownAt(): Long?

    /** How many Home openings showed the notice. */
    fun reconnectShownCount(): Int

    /** One more Home opening showed it; sets the first-shown time when there is none yet. */
    fun markReconnectShown(at: Long)
}

/**
 * Home's « Reconnecte la Synchro » in the new package (SPEC « Transfert local »): the handoff never
 * carries the Google connection (Play services grants it per package), so after it the Synchro is
 * signed out here. Shown while signed out after a finished import ([importedAt]), on the first
 * [MAX_OPENINGS] Home openings and within [MAX_AGE_MS] of the first one, whichever ends first.
 * Signed in after the import: the mark is written and the notice is gone for good on this device.
 * Never on an install without handoff, never for a household that came from com.replaybox older
 * than 1.1.1 ([SyncReconnectStore.oldOutdatedSeen]), never while the account is read, and not for
 * [GoogleAccountState.NeedsSignIn]: the Sync notice already says it. The caller is the new package
 * only; every method reads prefs: off the main thread.
 */
class SyncReconnect(
    private val importedAt: () -> Long?,
    private val store: SyncReconnectStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var account: GoogleAccountState? = null

    /** A Home opening not yet decided (the account was still being read). */
    private var openingPending = false

    /** This opening counted and showed the notice: it stays until the next opening or a sign-in. */
    private var shownThisOpening = false

    /** Home came to the foreground (once per activity start on Home); true while the notice shows. */
    @Synchronized
    fun opening(): Boolean {
        openingPending = true
        shownThisOpening = false
        return evaluate()
    }

    /** The Synchro's account changed; true while the notice shows. */
    @Synchronized
    fun account(state: GoogleAccountState?): Boolean {
        account = state
        return evaluate()
    }

    /** Re-read on each Home start: the age limit also ends an opening that lasts for days. */
    @Synchronized
    fun refresh(): Boolean = evaluate()

    private fun evaluate(): Boolean {
        if (importedAt() == null || store.oldOutdatedSeen() || store.syncReconnected()) return false
        when (account) {
            GoogleAccountState.SignedOut -> Unit
            is GoogleAccountState.SignedIn -> {
                store.markSyncReconnected()
                openingPending = false
                shownThisOpening = false
                return false
            }
            is GoogleAccountState.NeedsSignIn -> {
                openingPending = false
                return false
            }
            // Not read yet: the opening waits for it.
            null -> return false
        }
        val now = clock()
        if (openingPending) {
            openingPending = false
            if (allowed(store.reconnectFirstShownAt(), store.reconnectShownCount(), now)) {
                store.markReconnectShown(now)
                shownThisOpening = true
            }
        }
        return shownThisOpening && withinAge(store.reconnectFirstShownAt(), now)
    }

    companion object {
        /** Shown on the 1st, 2nd and 3rd Home openings, then never again (decision of 2026-12-20). */
        const val MAX_OPENINGS = 3

        /** Seven days after it was first shown, it stops for good. */
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        /** Whether one more opening may show it. */
        fun allowed(firstShownAt: Long?, shownCount: Int, now: Long): Boolean =
            shownCount < MAX_OPENINGS && withinAge(firstShownAt, now)

        private fun withinAge(firstShownAt: Long?, now: Long): Boolean =
            firstShownAt == null || now - firstShownAt < MAX_AGE_MS
    }
}

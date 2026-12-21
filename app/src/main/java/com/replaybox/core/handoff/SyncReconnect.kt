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

    /** Replaces a first-shown time written while the wall clock was wrong ([SyncReconnect.sane]). */
    fun restampReconnectFirstShown(at: Long)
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
        // A first-shown time from a wrong wall clock (the box before its network time, or set back
        // since): stamped again now, so the seven days count from a real time.
        val first = store.reconnectFirstShownAt()
        if (first != null && clockSet(now) && !sane(first, now)) store.restampReconnectFirstShown(now)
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

        /** Out of the background for more than this, MainActivity's start is a Home opening. */
        const val OPENING_AFTER_MS = 30_000L

        /**
         * Before this (2026-01-01 UTC), the wall clock is not set yet: no age is counted, and a
         * first-shown time stamped then is replaced once it is.
         */
        const val CLOCK_SET_AFTER_MS = 1_767_225_600_000L

        /**
         * Whether MainActivity's start is a Home opening: a cold start ([stoppedAt] null), or back
         * after more than [OPENING_AFTER_MS] in the background. Back from the installer, the
         * unknown-sources screen or a recreation (moments later) is not. Monotonic ms.
         */
        fun isOpening(stoppedAt: Long?, now: Long): Boolean = stoppedAt == null || now - stoppedAt > OPENING_AFTER_MS

        /** Whether one more opening may show it. */
        fun allowed(firstShownAt: Long?, shownCount: Int, now: Long): Boolean =
            shownCount < MAX_OPENINGS && withinAge(firstShownAt, now)

        fun clockSet(now: Long): Boolean = now >= CLOCK_SET_AFTER_MS

        /** A first-shown time stamped by a set clock, and not in the future. */
        fun sane(firstShownAt: Long, now: Long): Boolean = firstShownAt >= CLOCK_SET_AFTER_MS && firstShownAt <= now

        private fun withinAge(firstShownAt: Long?, now: Long): Boolean =
            firstShownAt == null || !clockSet(now) || !sane(firstShownAt, now) || now - firstShownAt < MAX_AGE_MS
    }
}

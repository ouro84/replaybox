package com.replaybox.core.handoff

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.google.GoogleAccountState
import org.junit.Test

class SyncReconnectTest {

    private class FakeStore(
        var reconnected: Boolean = false,
        var oldOutdated: Boolean = false,
        var firstShownAt: Long? = null,
        var count: Int = 0,
    ) : SyncReconnectStore {
        override fun syncReconnected(): Boolean = reconnected

        override fun markSyncReconnected() {
            reconnected = true
        }

        override fun oldOutdatedSeen(): Boolean = oldOutdated

        override fun markOldOutdatedSeen() {
            oldOutdated = true
        }

        override fun reconnectFirstShownAt(): Long? = firstShownAt

        override fun reconnectShownCount(): Int = count

        override fun markReconnectShown(at: Long) {
            if (firstShownAt == null) firstShownAt = at
            count++
        }

        override fun restampReconnectFirstShown(at: Long) {
            firstShownAt = at
        }
    }

    private val signedIn = GoogleAccountState.SignedIn("a@example.invalid")
    // 2026-12-20, a set wall clock.
    private var now = 1_797_724_800_000L
    private val day = 24 * 60 * 60 * 1000L

    private fun reconnect(store: FakeStore, importedAt: Long? = 5L) = SyncReconnect({ importedAt }, store, clock = { now })

    @Test
    fun `shows on a Home opening after the handoff while the Synchro is signed out`() {
        val store = FakeStore()
        val rule = reconnect(store)
        rule.account(GoogleAccountState.SignedOut)
        assertThat(rule.opening()).isTrue()
        assertThat(store.count).isEqualTo(1)
        assertThat(store.firstShownAt).isEqualTo(now)
        // Back to Home within the same opening: still shown, not counted again.
        assertThat(rule.refresh()).isTrue()
        assertThat(rule.account(GoogleAccountState.SignedOut)).isTrue()
        assertThat(store.count).isEqualTo(1)
    }

    @Test
    fun `an opening before the account is read waits for it`() {
        val store = FakeStore()
        val rule = reconnect(store)
        assertThat(rule.opening()).isFalse()
        assertThat(store.count).isEqualTo(0)
        assertThat(rule.account(GoogleAccountState.SignedOut)).isTrue()
        assertThat(store.count).isEqualTo(1)
    }

    @Test
    fun `no opening, no notice`() {
        val rule = reconnect(FakeStore())
        assertThat(rule.account(GoogleAccountState.SignedOut)).isFalse()
    }

    @Test
    fun `shown on the first three openings, then never again`() {
        val store = FakeStore()
        val rule = reconnect(store)
        rule.account(GoogleAccountState.SignedOut)
        repeat(3) {
            assertThat(rule.opening()).isTrue()
            now += 60_000
        }
        assertThat(rule.opening()).isFalse()
        assertThat(rule.refresh()).isFalse()
        assertThat(store.count).isEqualTo(3)
        // A new process reads the same marks.
        val next = reconnect(store)
        next.account(GoogleAccountState.SignedOut)
        assertThat(next.opening()).isFalse()
    }

    @Test
    fun `seven days after it was first shown, it stops - even within an opening`() {
        val store = FakeStore()
        val rule = reconnect(store)
        rule.account(GoogleAccountState.SignedOut)
        assertThat(rule.opening()).isTrue()
        now += 7 * day - 1
        assertThat(rule.refresh()).isTrue()
        now += 1
        assertThat(rule.refresh()).isFalse()
        assertThat(rule.opening()).isFalse()
        assertThat(store.count).isEqualTo(1)
    }

    @Test
    fun `allowed - three openings or seven days, whichever comes first`() {
        assertThat(SyncReconnect.allowed(null, 0, now)).isTrue()
        assertThat(SyncReconnect.allowed(now, 2, now + day)).isTrue()
        assertThat(SyncReconnect.allowed(now, 3, now + day)).isFalse()
        assertThat(SyncReconnect.allowed(now, 1, now + 7 * day)).isFalse()
    }

    @Test
    fun `never on an install without handoff`() {
        val store = FakeStore()
        val rule = reconnect(store, importedAt = null)
        rule.account(GoogleAccountState.SignedOut)
        assertThat(rule.opening()).isFalse()
        // Signing in before any handoff marks nothing: a later handoff still asks.
        assertThat(rule.account(signedIn)).isFalse()
        assertThat(store.reconnected).isFalse()
        assertThat(store.count).isEqualTo(0)
    }

    @Test
    fun `never for a household that came from com_replaybox older than 1_1_1`() {
        val store = FakeStore(oldOutdated = true)
        val rule = reconnect(store)
        rule.account(GoogleAccountState.SignedOut)
        assertThat(rule.opening()).isFalse()
        assertThat(store.count).isEqualTo(0)
    }

    @Test
    fun `not while the account is read, nor when Google asks for a new sign-in (the Sync notice says it)`() {
        val store = FakeStore()
        val rule = reconnect(store)
        assertThat(rule.account(null)).isFalse()
        assertThat(rule.account(GoogleAccountState.NeedsSignIn(null))).isFalse()
        assertThat(rule.opening()).isFalse()
        assertThat(store.count).isEqualTo(0)
    }

    @Test
    fun `signed in after the handoff - gone, and never again on this device`() {
        val store = FakeStore()
        val rule = reconnect(store)
        rule.account(GoogleAccountState.SignedOut)
        assertThat(rule.opening()).isTrue()
        assertThat(rule.account(signedIn)).isFalse()
        assertThat(store.reconnected).isTrue()
        // Signed out later: the household chose so, no reminder.
        assertThat(rule.account(GoogleAccountState.SignedOut)).isFalse()
        assertThat(rule.opening()).isFalse()
        assertThat(store.count).isEqualTo(1)
    }

    @Test
    fun `the sign-in mark outlives the process`() {
        val rule = reconnect(FakeStore(reconnected = true))
        rule.account(GoogleAccountState.SignedOut)
        assertThat(rule.opening()).isFalse()
    }

    @Test
    fun `a start is an opening when cold, or after more than 30 s in the background`() {
        assertThat(SyncReconnect.isOpening(null, 5_000)).isTrue()
        assertThat(SyncReconnect.isOpening(1_000, 31_001)).isTrue()
        // Back from the installer, the unknown-sources screen, a recreation.
        assertThat(SyncReconnect.isOpening(1_000, 31_000)).isFalse()
        assertThat(SyncReconnect.isOpening(1_000, 1_200)).isFalse()
    }

    @Test
    fun `a first-shown time in the future is stamped again, the seven days count from now`() {
        val store = FakeStore(firstShownAt = now + 30 * day, count = 1)
        val rule = reconnect(store)
        rule.account(GoogleAccountState.SignedOut)
        assertThat(rule.opening()).isTrue()
        assertThat(store.firstShownAt).isEqualTo(now)
        now += 7 * day
        assertThat(rule.refresh()).isFalse()
    }

    @Test
    fun `stamped before the clock was set - stamped again once it is, never expired at once`() {
        val boot = 946_684_800_000L // 2000-01-01, a box before its network time
        val store = FakeStore()
        val rule = SyncReconnect({ 5L }, store, clock = { now })
        val early = SyncReconnect({ 5L }, store, clock = { boot })
        early.account(GoogleAccountState.SignedOut)
        assertThat(early.opening()).isTrue()
        assertThat(store.firstShownAt).isEqualTo(boot)
        // No age while the clock is not set.
        assertThat(early.refresh()).isTrue()
        rule.account(GoogleAccountState.SignedOut)
        assertThat(rule.opening()).isTrue()
        assertThat(store.firstShownAt).isEqualTo(now)
        assertThat(store.count).isEqualTo(2)
    }
}

package com.replaybox.core.handoff

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.google.GoogleAccountState
import org.junit.Test

class SyncReconnectTest {

    private class FakeStore(var done: Boolean = false) : SyncReconnectStore {
        var marks = 0

        override fun syncReconnected(): Boolean = done

        override fun markSyncReconnected() {
            marks++
            done = true
        }
    }

    private val signedIn = GoogleAccountState.SignedIn("a@example.invalid")

    @Test
    fun `shows after the handoff while the Synchro is signed out`() {
        val store = FakeStore()
        val reconnect = SyncReconnect(importedAt = { 5L }, store = store)
        assertThat(reconnect.update(GoogleAccountState.SignedOut)).isTrue()
        assertThat(store.marks).isEqualTo(0)
    }

    @Test
    fun `never on an install without handoff`() {
        val store = FakeStore()
        val reconnect = SyncReconnect(importedAt = { null }, store = store)
        assertThat(reconnect.update(GoogleAccountState.SignedOut)).isFalse()
        // Signing in before any handoff marks nothing: a later handoff still asks.
        assertThat(reconnect.update(signedIn)).isFalse()
        assertThat(store.marks).isEqualTo(0)
    }

    @Test
    fun `not while the account is read, nor when Google asks for a new sign-in (the Sync notice says it)`() {
        val reconnect = SyncReconnect(importedAt = { 5L }, store = FakeStore())
        assertThat(reconnect.update(null)).isFalse()
        assertThat(reconnect.update(GoogleAccountState.NeedsSignIn(null))).isFalse()
    }

    @Test
    fun `signed in after the handoff - gone, and never again on this device`() {
        val store = FakeStore()
        val reconnect = SyncReconnect(importedAt = { 5L }, store = store)
        assertThat(reconnect.update(GoogleAccountState.SignedOut)).isTrue()
        assertThat(reconnect.update(signedIn)).isFalse()
        assertThat(store.marks).isEqualTo(1)
        // Signed out later: the household chose so, no reminder.
        assertThat(reconnect.update(GoogleAccountState.SignedOut)).isFalse()
        assertThat(reconnect.update(signedIn)).isFalse()
        assertThat(store.marks).isEqualTo(1)
    }

    @Test
    fun `the mark outlives the process`() {
        val reconnect = SyncReconnect(importedAt = { 5L }, store = FakeStore(done = true))
        assertThat(reconnect.update(GoogleAccountState.SignedOut)).isFalse()
    }
}

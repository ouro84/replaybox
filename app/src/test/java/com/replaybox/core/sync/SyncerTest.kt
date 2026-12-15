package com.replaybox.core.sync

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import org.junit.Test

/**
 * The entry point the Drive transport calls with the remote file's text: what to upload, and
 * the refusals that must leave the remote file alone.
 */
class SyncerTest {

    private val store = FakeSyncStore(fixture("conflict/box.json"))
    private var now = SyncMergeTest.NOW
    private val syncer = Syncer(store, clock = { now })

    @Test
    fun `no remote file yet uploads this device's document`() = blocking<Unit> {
        val outcome = syncer.sync(remote = null) as SyncOutcome.Merged

        val uploaded = (SyncCodec.decode(outcome.upload!!) as SyncCodec.Decoded.Ok).document
        assertThat(uploaded.profiles).isEqualTo(fixture("conflict/box.json").canonical().profiles)
        assertThat(outcome.applied.isEmpty).isTrue()
        assertThat(outcome.stale).isFalse()
    }

    @Test
    fun `a remote edit is applied here and the merged document goes up`() = blocking<Unit> {
        val outcome = syncer.sync(syncFixture("conflict/phone.json")) as SyncOutcome.Merged

        assertThat(store.document.profile("foyer").progress("ftv:cesar-wagner-s3e2").positionSeconds).isEqualTo(2400)
        val uploaded = (SyncCodec.decode(outcome.upload!!) as SyncCodec.Decoded.Ok).document
        assertThat(uploaded.profiles).isEqualTo(store.document.profiles)
        assertThat(uploaded.newestAt).isEqualTo(1797200000000) // the phone's settings, the household's latest date
    }

    @Test
    fun `a remote already up to date is not written again`() = blocking<Unit> {
        val first = syncer.sync(syncFixture("conflict/phone.json")) as SyncOutcome.Merged

        val second = syncer.sync(first.upload) as SyncOutcome.Merged

        assertThat(second.upload).isNull()
        assertThat(second.applied.isEmpty).isTrue()
    }

    @Test
    fun `a newer or unreadable remote is refused and nothing changes`() = blocking<Unit> {
        val before = store.document

        assertThat(syncer.sync(syncFixture("newer-format.json"))).isEqualTo(SyncOutcome.RemoteTooNew(2))
        assertThat(syncer.sync(syncFixture("unreadable.json"))).isInstanceOf(SyncOutcome.RemoteUnreadable::class.java)
        assertThat(store.document).isEqualTo(before)
        assertThat(store.applyCalls).isEqualTo(0)
    }

    @Test
    fun `a change skipped for a newer local write is reported`() = blocking<Unit> {
        store.skipAll = true

        val outcome = syncer.sync(syncFixture("conflict/phone.json")) as SyncOutcome.Merged

        assertThat(outcome.stale).isTrue()
        assertThat(outcome.applied.isEmpty).isTrue()
    }

    @Test
    fun `a clock set before this build refuses to sync`() = blocking<Unit> {
        now = Syncer.EARLIEST_PLAUSIBLE_NOW - 1

        val outcome = syncer.sync(syncFixture("conflict/phone.json"))

        assertThat(outcome).isInstanceOf(SyncOutcome.ClockSuspect::class.java)
        assertThat(store.applyCalls).isEqualTo(0)
    }

    @Test
    fun `a clock more than a day behind the household's newest change refuses to sync`() = blocking<Unit> {
        now = 1797200000000 - Syncer.MAX_CLOCK_SKEW_MS - 1 // the phone's settings changed at 1797200000000

        assertThat(syncer.sync(syncFixture("conflict/phone.json"))).isInstanceOf(SyncOutcome.ClockSuspect::class.java)

        now = 1797200000000 - Syncer.MAX_CLOCK_SKEW_MS
        assertThat(syncer.sync(syncFixture("conflict/phone.json"))).isInstanceOf(SyncOutcome.Merged::class.java)
    }

    @Test
    fun `a clock more than a day off the server's refuses to sync, ahead or behind`() = blocking<Unit> {
        val day = Syncer.MAX_CLOCK_SKEW_MS

        assertThat(syncer.sync(null, serverNow = now - day - 1)).isInstanceOf(SyncOutcome.ClockSuspect::class.java)
        assertThat(syncer.sync(null, serverNow = now + day + 1)).isInstanceOf(SyncOutcome.ClockSuspect::class.java)
        assertThat(syncer.sync(null, serverNow = now + day)).isInstanceOf(SyncOutcome.Merged::class.java)
        assertThat(store.applyCalls).isEqualTo(1)
    }
}

/** In-memory [SyncStore]: applies the changes to its document, as Room would. */
class FakeSyncStore(var document: SyncDocument) : SyncStore {
    var applyCalls = 0
    var skipAll = false

    override suspend fun snapshot(): SyncDocument = document

    override suspend fun apply(changes: LocalChanges): LocalChanges {
        applyCalls++
        if (skipAll) return LocalChanges()
        document = document.toRows().applied(changes).toDocument()
        return changes
    }
}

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
    private val syncer = Syncer(store, clock = { SyncMergeTest.NOW })

    @Test
    fun `no remote file yet uploads this device's document`() = blocking<Unit> {
        val outcome = syncer.sync(remote = null) as SyncOutcome.Merged

        assertThat(outcome.upload).isEqualTo(SyncCodec.encode(fixture("conflict/box.json")))
        assertThat(outcome.applied.isEmpty).isTrue()
        assertThat(outcome.stale).isFalse()
    }

    @Test
    fun `a remote edit is applied here and the merged document goes up`() = blocking<Unit> {
        val outcome = syncer.sync(syncFixture("conflict/phone.json")) as SyncOutcome.Merged

        assertThat(store.document.profile("foyer").progress("ftv:cesar-wagner-s3e2").positionSeconds).isEqualTo(2400)
        assertThat(SyncCodec.decode(outcome.upload!!)).isEqualTo(SyncCodec.Decoded.Ok(store.document))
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

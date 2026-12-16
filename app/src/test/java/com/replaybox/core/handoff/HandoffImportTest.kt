package com.replaybox.core.handoff

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.StoredCredentials
import com.replaybox.core.profile.Profiles
import com.replaybox.core.sync.FakeSyncStore
import com.replaybox.core.sync.LocalChanges
import com.replaybox.core.sync.SyncCodec
import com.replaybox.core.sync.SyncDocument
import com.replaybox.core.sync.SyncFavorite
import com.replaybox.core.sync.SyncProfile
import com.replaybox.core.sync.SyncProgress
import com.replaybox.core.sync.SyncStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test
import java.io.IOException

/**
 * The import side on fakes: when it runs at all, and that a failure never leaves a half-import
 * that blocks the next attempt.
 */
class HandoffImportTest {

    private val household = SyncDocument(
        profiles = listOf(
            SyncProfile("foyer", "Maison", 2, createdAt = 10, updatedAt = 50),
            SyncProfile(
                "zoe", "Zoé", 3, createdAt = 20, updatedAt = 30,
                progress = listOf(SyncProgress("e1", 754, 3600, 100, showId = "s1")),
                favorites = listOf(SyncFavorite("s1", 40, 40)),
            ),
        ),
    )
    private val device = HandoffDevice(currentProfileId = "zoe", maxHeight = 720, m6DeviceId = "m6-device")
    private val payload = HandoffPayload(
        sync = SyncCodec.encode(household),
        device = device,
        credentials = listOf(HandoffCredential("tf1", "a@example.com", "pw-tf1"), HandoffCredential("m6", "b@example.com", "pw-m6")),
    )

    private val peer = FakePeer(HandoffCodec.encode(payload))
    private val flags = FakeFlags()
    private val pristineFoyer = SyncProfile(Profiles.FOYER_ID, "Foyer", 1, createdAt = 5, updatedAt = Profiles.PRISTINE_AT)
    private val store = FakeSyncStore(SyncDocument(profiles = listOf(pristineFoyer)))
    private val deviceStore = FakeDeviceStore()
    private val tf1 = FakeCredentials()
    private val m6 = FakeCredentials()

    private fun import(self: String = HandoffPackages.NEW, syncStore: SyncStore = store) =
        HandoffImport(self, peer, flags, syncStore, deviceStore, mapOf("tf1" to tf1, "m6" to m6), clock = { 1_000L })

    private fun assertNothingWritten() {
        assertThat(store.applyCalls).isEqualTo(0)
        assertThat(deviceStore.restored).isNull()
        assertThat(tf1.value).isNull()
        assertThat(m6.value).isNull()
        assertThat(flags.importedAt()).isNull()
    }

    @Test
    fun `brings the household, the device settings and the credentials into a pristine device`() = runBlocking {
        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        assertThat(store.document).isEqualTo(household.canonical())
        assertThat(deviceStore.restored).isEqualTo(device)
        assertThat(tf1.value).isEqualTo("a@example.com" to "pw-tf1")
        assertThat(m6.value).isEqualTo("b@example.com" to "pw-m6")
        assertThat(flags.importedAt()).isEqualTo(1_000L)
        assertThat(flags.started()).isTrue()
    }

    @Test
    fun `a device with no profile yet is pristine too`() = runBlocking {
        store.document = SyncDocument()

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)
        assertThat(store.document).isEqualTo(household.canonical())
    }

    @Test
    fun `com_replaybox itself imports nothing`() = runBlocking {
        assertThat(import(self = HandoffPackages.OLD).run()).isEqualTo(HandoffOutcome.SAME_PACKAGE)
        assertThat(peer.reads).isEqualTo(0)
        assertNothingWritten()
    }

    @Test
    fun `nothing runs again once done`() = runBlocking {
        flags.markImported(5)

        assertThat(import().run()).isEqualTo(HandoffOutcome.ALREADY_DONE)
        assertThat(peer.reads).isEqualTo(0)
        assertThat(store.applyCalls).isEqualTo(0)
    }

    @Test
    fun `nothing happens without com_replaybox`() = runBlocking {
        peer.installed = false

        assertThat(import().run()).isEqualTo(HandoffOutcome.OLD_MISSING)
        assertThat(peer.reads).isEqualTo(0)
        assertNothingWritten()
    }

    @Test
    fun `a com_replaybox signed by another key is never read`() = runBlocking {
        peer.sameSigner = false

        assertThat(import().run()).isEqualTo(HandoffOutcome.SIGNATURE_MISMATCH)
        assertThat(peer.reads).isEqualTo(0)
        assertNothingWritten()
    }

    @Test
    fun `a device with a profile of its own is left alone`() = runBlocking {
        store.document = SyncDocument(profiles = listOf(pristineFoyer, SyncProfile("léo", "Léo", 0, 7, 7)))

        assertThat(import().run()).isEqualTo(HandoffOutcome.NOT_PRISTINE)
        assertThat(peer.reads).isEqualTo(0)
        assertNothingWritten()
    }

    @Test
    fun `a renamed foyer, a pin or a setting is not pristine`() = runBlocking {
        val edits = listOf(
            pristineFoyer.copy(name = "Maison", updatedAt = 9),
            pristineFoyer.copy(favorites = listOf(SyncFavorite("s1", 9, 9))),
            pristineFoyer.copy(deletedAt = 9),
        )
        for (edit in edits) {
            store.document = SyncDocument(profiles = listOf(edit))
            assertThat(import().run()).isEqualTo(HandoffOutcome.NOT_PRISTINE)
        }
        assertThat(peer.reads).isEqualTo(0)
    }

    @Test
    fun `a device with credentials of its own is left alone`() = runBlocking {
        m6.save("mine@example.com", "mine")

        assertThat(import().run()).isEqualTo(HandoffOutcome.NOT_PRISTINE)
        assertThat(peer.reads).isEqualTo(0)
        assertThat(m6.value).isEqualTo("mine@example.com" to "mine")
        assertThat(store.applyCalls).isEqualTo(0)
    }

    @Test
    fun `a resumed import only fills the credentials still missing`() = runBlocking {
        flags.markStarted()
        tf1.save("mine@example.com", "mine")

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        assertThat(tf1.value).isEqualTo("mine@example.com" to "mine")
        assertThat(m6.value).isEqualTo("b@example.com" to "pw-m6")
    }

    @Test
    fun `a refused or cut read changes nothing and tries again later`() = runBlocking {
        peer.failure = IOException("refused")

        assertThat(import().run()).isEqualTo(HandoffOutcome.FAILED)
        assertNothingWritten()
        assertThat(flags.started()).isFalse()

        peer.failure = null
        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)
    }

    @Test
    fun `an unreadable payload changes nothing`() = runBlocking {
        peer.text = HandoffCodec.encode(payload).dropLast(10)

        assertThat(import().run()).isEqualTo(HandoffOutcome.FAILED)
        assertNothingWritten()
    }

    @Test
    fun `a payload of a newer version changes nothing`() = runBlocking {
        peer.text = HandoffCodec.encode(payload).replaceFirst("\"format\":1", "\"format\":2")

        assertThat(import().run()).isEqualTo(HandoffOutcome.TOO_NEW)
        assertNothingWritten()
    }

    @Test
    fun `a failed database write leaves the settings, the credentials and the flag untouched, and the next launch finishes`() = runBlocking {
        val failing = object : SyncStore by store {
            override suspend fun apply(changes: LocalChanges): LocalChanges = throw IllegalStateException("disk full")
        }

        assertThat(import(syncStore = failing).run()).isEqualTo(HandoffOutcome.FAILED)
        assertNothingWritten()

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)
        assertThat(store.document).isEqualTo(household.canonical())
        assertThat(tf1.value).isEqualTo("a@example.com" to "pw-tf1")
    }

    @Test
    fun `an import abandoned while it reads writes nothing`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        peer.beforeRead = { gate.await() }
        val import = import()

        val run = async { import.run() }
        yield()
        assertThat(import.abandon()).isTrue()
        gate.complete(Unit)

        assertThat(run.await()).isEqualTo(HandoffOutcome.ABANDONED)
        assertNothingWritten()
        assertThat(flags.started()).isFalse()
    }

    @Test
    fun `a finished import cannot be abandoned after the fact`() = runBlocking {
        val import = import()
        import.run()

        assertThat(import.abandon()).isFalse()
    }
}

class FakePeer(var text: String) : HandoffPeer {
    var installed = true
    var sameSigner = true
    var failure: Exception? = null
    var reads = 0
    var beforeRead: suspend () -> Unit = {}

    override fun installed() = installed

    override fun sameSigner() = sameSigner

    override suspend fun read(): String {
        reads++
        beforeRead()
        failure?.let { throw it }
        return text
    }
}

class FakeFlags : HandoffFlags {
    private var importedAt: Long? = null
    private var started = false

    override fun importedAt() = importedAt

    override fun started() = started

    override fun markStarted() {
        started = true
    }

    override fun markImported(at: Long) {
        importedAt = at
    }
}

class FakeDeviceStore(var device: HandoffDevice = HandoffDevice()) : HandoffDeviceStore {
    var restored: HandoffDevice? = null

    override fun read() = device

    override fun restore(device: HandoffDevice) {
        restored = device
    }
}

class FakeCredentials(var value: Pair<String, String>? = null) : StoredCredentials {
    override fun read() = value

    override fun save(email: String, password: String) {
        value = email to password
    }

    override fun clear() {
        value = null
    }
}

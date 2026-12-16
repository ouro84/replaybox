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

    private val events = mutableListOf<String>()
    private val peer = FakePeer(HandoffCodec.encode(payload))
    private val flags = FakeFlags(events)
    private val pristineFoyer = SyncProfile(Profiles.FOYER_ID, "Foyer", 1, createdAt = 5, updatedAt = Profiles.PRISTINE_AT)
    private val store = FakeSyncStore(SyncDocument(profiles = listOf(pristineFoyer)))
    private val deviceStore = FakeDeviceStore(events = events)
    private val tf1 = FakeCredentials(name = "tf1", events = events)
    private val m6 = FakeCredentials(name = "m6", events = events)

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
    fun `every write is on disk before the done flag, in order`() = runBlocking {
        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        // The household goes in one Room transaction between started and device.
        assertThat(events).containsExactly("pending", "started", "device", "tf1", "m6", "imported").inOrder()
        assertThat(tf1.lazyWrites).isEqualTo(0)
        assertThat(m6.lazyWrites).isEqualTo(0)
    }

    @Test
    fun `com_replaybox without the export marks the import owed and writes nothing else`() = runBlocking {
        peer.providerPackage = null

        assertThat(import().run()).isEqualTo(HandoffOutcome.OLD_OUTDATED)
        assertThat(peer.reads).isEqualTo(0)
        assertNothingWritten()
        assertThat(flags.pending()).isTrue()
        assertThat(flags.started()).isFalse()
    }

    @Test
    fun `an owed import still comes over once the user has used this app, merged`() = runBlocking {
        // First launch: com.replaybox 1.1.0, no export.
        peer.providerPackage = null
        assertThat(import().run()).isEqualTo(HandoffOutcome.OLD_OUTDATED)
        // The user then makes a Profile of their own, signs in to TF1+ and picks a quality.
        val mine = SyncProfile("léo", "Léo", 0, createdAt = 2_000, updatedAt = 2_000)
        store.document = SyncDocument(profiles = listOf(pristineFoyer, mine))
        tf1.save("mine@example.com", "mine")
        deviceStore.device = HandoffDevice(currentProfileId = "léo", maxHeight = 1080)
        // com.replaybox is updated to 1.1.1.
        peer.providerPackage = HandoffPackages.OLD

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        assertThat(store.document.profiles.map { it.id }).containsExactly("foyer", "zoe", "léo")
        assertThat(store.document.profiles.first { it.id == "foyer" }.name).isEqualTo("Maison")
        assertThat(store.document.profiles.first { it.id == "zoe" }.progress).isNotEmpty()
        assertThat(tf1.value).isEqualTo("mine@example.com" to "mine")
        assertThat(m6.value).isEqualTo("b@example.com" to "pw-m6")
        // This device's own choices stay; what it never set comes over.
        assertThat(deviceStore.restored).isEqualTo(HandoffDevice(m6DeviceId = "m6-device"))
    }

    @Test
    fun `a first launch cut by the timeout is not stranded once the user has used this app`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        peer.beforeRead = { gate.await() }
        val first = import()
        val run = async { first.run() }
        yield()
        assertThat(first.abandon()).isTrue()
        gate.complete(Unit)
        assertThat(run.await()).isEqualTo(HandoffOutcome.ABANDONED)
        peer.beforeRead = {}
        store.document = SyncDocument(profiles = listOf(pristineFoyer.copy(favorites = listOf(SyncFavorite("s9", 900, 900)))))

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)

        assertThat(store.document.profiles.map { it.id }).containsExactly("foyer", "zoe")
        assertThat(store.document.profiles.first { it.id == "foyer" }.favorites.map { it.showId }).contains("s9")
    }

    @Test
    fun `a first launch that failed is not stranded either`() = runBlocking<Unit> {
        peer.failure = IOException("transient")
        assertThat(import().run()).isEqualTo(HandoffOutcome.FAILED)
        peer.failure = null
        store.document = SyncDocument(profiles = listOf(pristineFoyer, SyncProfile("léo", "Léo", 0, 7, 7)))

        assertThat(import().run()).isEqualTo(HandoffOutcome.IMPORTED)
        assertThat(store.document.profiles.map { it.id }).containsExactly("foyer", "zoe", "léo")
    }

    @Test
    fun `without com_replaybox at the first launch nothing is owed`() = runBlocking {
        peer.installed = false
        assertThat(import().run()).isEqualTo(HandoffOutcome.OLD_MISSING)
        assertThat(flags.pending()).isFalse()
    }

    @Test
    fun `an authority held by another app is never read`() = runBlocking {
        peer.providerPackage = "com.example.squatter"

        assertThat(import().run()).isEqualTo(HandoffOutcome.FAILED)
        assertThat(peer.reads).isEqualTo(0)
        assertNothingWritten()
    }

    @Test
    fun `the export keeps the household and the other accounts when one account cannot be read`() = runBlocking<Unit> {
        val broken = object : StoredCredentials by FakeCredentials() {
            override fun read(): Pair<String, String>? = throw IllegalStateException("keyset lost")
        }
        val export = HandoffExport(
            FakeSyncStore(household),
            FakeDeviceStore(device),
            mapOf("tf1" to broken, "m6" to FakeCredentials("b@example.com" to "pw-m6")),
        )

        val payload = export.payload()

        assertThat(SyncCodec.decode(payload.sync)).isInstanceOf(SyncCodec.Decoded.Ok::class.java)
        assertThat(payload.credentials.map { it.providerId }).containsExactly("m6")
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
    var providerPackage: String? = HandoffPackages.OLD
    var failure: Exception? = null
    var reads = 0
    var beforeRead: suspend () -> Unit = {}

    override fun installed() = installed

    override fun sameSigner() = sameSigner

    override fun providerPackage() = providerPackage

    override suspend fun read(): String {
        reads++
        beforeRead()
        failure?.let { throw it }
        return text
    }
}

/** [events] (shared by the fakes of one test) records each durable write in order. */
class FakeFlags(private val events: MutableList<String> = mutableListOf()) : HandoffFlags {
    private var importedAt: Long? = null
    private var started = false
    private var pending = false

    override fun importedAt() = importedAt

    override fun started() = started

    override fun pending() = pending

    override fun markStarted() {
        started = true
        events += "started"
    }

    override fun markPending() {
        pending = true
        events += "pending"
    }

    override fun markImported(at: Long) {
        importedAt = at
        events += "imported"
    }
}

class FakeDeviceStore(
    var device: HandoffDevice = HandoffDevice(),
    private val events: MutableList<String> = mutableListOf(),
) : HandoffDeviceStore {
    var restored: HandoffDevice? = null

    override fun read() = device

    override fun restore(device: HandoffDevice) {
        restored = device
        events += "device"
    }
}

class FakeCredentials(
    var value: Pair<String, String>? = null,
    private val name: String = "account",
    private val events: MutableList<String> = mutableListOf(),
) : StoredCredentials {
    /** Writes through [save] only (not on disk when it returns). */
    var lazyWrites = 0

    override fun read() = value

    override fun save(email: String, password: String) {
        value = email to password
        lazyWrites++
    }

    override fun saveNow(email: String, password: String) {
        value = email to password
        events += name
    }

    override fun clear() {
        value = null
    }
}

package com.replaybox.core.handoff

import com.replaybox.core.account.StoredCredentials
import com.replaybox.core.profile.Profiles
import com.replaybox.core.sync.SyncCodec
import com.replaybox.core.sync.SyncDocument
import com.replaybox.core.sync.SyncMerge
import com.replaybox.core.sync.SyncStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Device settings outside the Sync document ([HandoffDevice]): SharedPreferences on the device, a fake in tests. */
interface HandoffDeviceStore {
    fun read(): HandoffDevice

    /** Writes the values [device] holds; a null one leaves this device's value as it is. */
    fun restore(device: HandoffDevice)
}

/** The import's own marks on this device. */
interface HandoffFlags {
    /** When the import finished (epoch ms), null until then: it never runs again after. */
    fun importedAt(): Long?

    /** Set right before the first write, so an import cut halfway is finished at the next launch. */
    fun started(): Boolean

    fun markStarted()

    /**
     * Set the first time this device saw com.replaybox installed while its own data was still
     * pristine: from then on the import is owed, even once the user has used this app (a first
     * launch that timed out, failed or met a com.replaybox without the export). It then merges.
     */
    fun pending(): Boolean

    fun markPending()

    fun markImported(at: Long)
}

/** com.replaybox, as the new package sees it. */
interface HandoffPeer {
    fun installed(): Boolean

    /** Signed by the release key of the signing kit ([HandoffSigner]). */
    fun sameSigner(): Boolean

    /**
     * The package that holds [HandoffPackages.AUTHORITY] on this device, null when none does
     * (a com.replaybox older than 1.1.1 has no export).
     */
    fun providerPackage(): String?

    /** The payload's text; throws when it cannot be read (refused, cut, too big). */
    suspend fun read(): String
}

/**
 * Whether the other package is signed like Replaybox. From API 28 the signing kit's lineage
 * (debug key, then release key) would let an APK signed with the debug key alone pass a plain
 * signature check: the release certificate is required by its SHA-256 ([RELEASE_CERT_SHA256]),
 * on top of matching signatures. API 26-27 know no lineage: the APK is signed with the debug key
 * there (`apksigner` v1/v2 signer), and matching signatures is the check.
 */
object HandoffSigner {
    /** SHA-256 of the release certificate of the signing kit (`apksigner verify --print-certs`). */
    const val RELEASE_CERT_SHA256 = "b889e7ec8c97b9232dc6ce2065c767d5edf5077cc46f936d688e78b4606dd786"

    /** First API with signing certificate lineage (`PackageManager.hasSigningCertificate`). */
    const val LINEAGE_API = 28

    fun releaseCertDigest(): ByteArray = RELEASE_CERT_SHA256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    fun trusted(sdkInt: Int, hasReleaseCert: () -> Boolean, signaturesMatch: () -> Boolean): Boolean =
        if (sdkInt >= LINEAGE_API) hasReleaseCert() && signaturesMatch() else signaturesMatch()
}

/**
 * Export side, in com.replaybox: the payload from this device's stores. The household is the Sync
 * snapshot (every Profile and row, tombstones included); [accounts] are the Providers' credential
 * stores by Provider id, read as they are.
 */
class HandoffExport(
    private val store: SyncStore,
    private val device: HandoffDeviceStore,
    private val accounts: Map<String, StoredCredentials>,
) {
    suspend fun payload(): HandoffPayload = HandoffPayload(
        sync = SyncCodec.encode(store.snapshot()),
        device = device.read(),
        // One unreadable account (a broken keyset) must not cost the household nor the others.
        credentials = accounts.mapNotNull { (id, stored) ->
            runCatching { stored.read() }.getOrNull()?.let { (email, password) -> HandoffCredential(id, email, password) }
        },
    )
}

/** Whether a caller may read the payload: this app is com.replaybox, the caller is exactly the new package and signed like it. */
object HandoffAccess {
    /** [sameSigner] is asked last, only for the new package. */
    fun allowed(selfPackage: String, callerPackages: Array<String>?, sameSigner: () -> Boolean): Boolean =
        selfPackage == HandoffPackages.OLD &&
            callerPackages != null &&
            callerPackages.toList() == listOf(HandoffPackages.NEW) &&
            sameSigner()
}

/** Outcome of one [HandoffImport.run]. Only [IMPORTED] sets the done flag; the others try again at the next launch. */
enum class HandoffOutcome {
    /** This app is com.replaybox itself. */
    SAME_PACKAGE,
    ALREADY_DONE,
    OLD_MISSING,
    SIGNATURE_MISMATCH,

    /** This device already had data of its own when it first saw com.replaybox: nothing is brought over. */
    NOT_PRISTINE,

    /** com.replaybox is older than 1.1.1 (no export): Home asks to update it, the import stays owed. */
    OLD_OUTDATED,

    /** The payload was written by a newer com.replaybox. */
    TOO_NEW,

    /** Unreadable payload, refused read, failed write: nothing changed, or an idempotent retry finishes it. */
    FAILED,

    /** The startup stopped waiting before the first write: nothing written. */
    ABANDONED,
    IMPORTED,
}

/**
 * Import side, in the new package (SPEC « Transfert local »): once, brings com.replaybox's data
 * over. It is owed when this device first sees com.replaybox while its own data is pristine (the
 * [HandoffFlags.pending] mark); a device that already had data of its own then is left alone.
 * Writes go in this order, each on disk before the next: the started mark, the household (one
 * Room transaction: a copy of OLD's rows on a pristine device, the Sync merge once the user has
 * used this app), the device settings (all on a pristine device, else only those not set here),
 * the credentials (only where this device has none), then the done flag. A failure after the
 * started mark is finished by the next launch: the merge is idempotent and the settings and
 * credentials still only fill what is missing.
 */
class HandoffImport(
    private val selfPackage: String,
    private val peer: HandoffPeer,
    private val flags: HandoffFlags,
    private val store: SyncStore,
    private val device: HandoffDeviceStore,
    private val accounts: Map<String, StoredCredentials>,
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** Steps and outcomes only: never a value of the payload. */
    private val log: (String) -> Unit = {},
) {
    private val phase = AtomicInteger(READING)

    /** Stops the import if it has not started writing; true when it will write nothing. */
    fun abandon(): Boolean = phase.compareAndSet(READING, ABANDONED) || phase.get() == ABANDONED

    suspend fun run(): HandoffOutcome {
        val outcome = try {
            attempt()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // The class only: a message could quote a value.
            log("failed: ${error.javaClass.simpleName}")
            HandoffOutcome.FAILED
        }
        phase.compareAndSet(READING, DONE)
        log("outcome: $outcome")
        return outcome
    }

    private suspend fun attempt(): HandoffOutcome {
        if (selfPackage == HandoffPackages.OLD) return HandoffOutcome.SAME_PACKAGE
        if (flags.importedAt() != null) return HandoffOutcome.ALREADY_DONE
        if (!peer.installed()) return HandoffOutcome.OLD_MISSING
        if (!peer.sameSigner()) return HandoffOutcome.SIGNATURE_MISMATCH
        if (!flags.started() && !flags.pending()) {
            if (!(store.snapshot().isPristine() && accounts.values.all { it.read() == null })) return HandoffOutcome.NOT_PRISTINE
            flags.markPending()
        }
        when (peer.providerPackage()) {
            null -> return HandoffOutcome.OLD_OUTDATED
            HandoffPackages.OLD -> Unit
            else -> {
                // Another app holds the authority: never read it.
                log("authority held by another package")
                return HandoffOutcome.FAILED
            }
        }
        val decoded = when (val result = HandoffCodec.decode(peer.read())) {
            is HandoffCodec.Decoded.Ok -> result
            is HandoffCodec.Decoded.TooNew -> return HandoffOutcome.TOO_NEW
            is HandoffCodec.Decoded.Unreadable -> {
                log("unreadable: ${result.reason}")
                return HandoffOutcome.FAILED
            }
        }
        if (!phase.compareAndSet(READING, WRITING)) return HandoffOutcome.ABANDONED
        flags.markStarted()
        val local = store.snapshot()
        // The household as com.replaybox's own next merge sees it (old tombstones collected).
        val household = SyncMerge.merge(decoded.household, null, clock()).merged
        // Pristine: an exact copy. Merged, two unedited « Foyer » would tie and the new install's
        // random colour could win. Resumed after the user changed something: last write wins.
        val pristine = local.isPristine()
        val changes = if (pristine) SyncMerge.changesTo(local, household) else SyncMerge.merge(local, household, clock()).changes
        store.apply(changes)
        val payload = decoded.payload
        device.restore(if (pristine) payload.device else payload.device.missingFrom(device.read()))
        for (credential in payload.credentials) {
            val stored = accounts[credential.providerId] ?: continue
            if (stored.read() == null) stored.saveNow(credential.email, credential.password)
        }
        flags.markImported(clock())
        return HandoffOutcome.IMPORTED
    }

    private companion object {
        const val READING = 0
        const val WRITING = 1
        const val ABANDONED = 2
        const val DONE = 3
    }
}

/** Only the values [here] has not set: a used device keeps its own choices. */
fun HandoffDevice.missingFrom(here: HandoffDevice) = HandoffDevice(
    currentProfileId = currentProfileId.takeIf { here.currentProfileId == null },
    maxHeight = maxHeight.takeIf { here.maxHeight == null },
    m6DeviceId = m6DeviceId.takeIf { here.m6DeviceId == null },
)

/** What Home tells about the local handoff, in the new package; null: nothing. */
enum class HandoffNotice {
    /** Everything came over and com.replaybox is still installed: it can go. */
    DONE,

    /** The import is owed but com.replaybox has no export yet: update it first. */
    UPDATE_OLD,
    ;

    companion object {
        fun of(importedAt: Long?, pending: Boolean, oldInstalled: Boolean, oldExports: () -> Boolean): HandoffNotice? = when {
            !oldInstalled -> null
            importedAt != null -> DONE
            pending && !oldExports() -> UPDATE_OLD
            else -> null
        }
    }
}

/**
 * Nothing of this device's own: no Profile, or only the « Foyer » every install makes, unedited
 * ([Profiles.PRISTINE_AT]) and without settings nor rows.
 */
fun SyncDocument.isPristine(): Boolean {
    val only = profiles.singleOrNull() ?: return profiles.isEmpty()
    return only.id == Profiles.FOYER_ID &&
        only.deletedAt == null &&
        only.updatedAt == Profiles.PRISTINE_AT &&
        only.settings == null &&
        only.progress.isEmpty() &&
        only.favorites.isEmpty() &&
        only.dismissals.isEmpty()
}

/**
 * What the app's first reads (the Profiles, the Providers' accounts) wait for: the import's end,
 * at most [timeoutMs]. Past it the import is abandoned if it has not started writing (it tries
 * again at the next launch), else awaited: its writes are local and short.
 */
class HandoffGate(
    private val run: Deferred<HandoffOutcome>,
    private val abandon: () -> Boolean,
    private val timeoutMs: Long,
) {
    @Volatile private var open = false

    suspend fun await() {
        if (open) return
        try {
            val done = withTimeoutOrNull(timeoutMs) { run.await() }
            if (done == null && !abandon()) run.await()
        } catch (error: CancellationException) {
            // The caller cancelled: it goes on cancelling. The import's own cancellation opens the gate.
            currentCoroutineContext().ensureActive()
        } catch (error: Throwable) {
            // The import failed outside its own catch (an Error such as OOM): the app still starts,
            // without its data this time; the import tries again at the next launch.
        }
        open = true
    }

    companion object {
        /** Nothing to wait for (com.replaybox itself has nothing to import). */
        fun opened(): HandoffGate =
            HandoffGate(CompletableDeferred(HandoffOutcome.SAME_PACKAGE), abandon = { true }, timeoutMs = 0).apply { open = true }
    }
}

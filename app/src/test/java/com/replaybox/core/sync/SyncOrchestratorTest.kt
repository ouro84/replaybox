package com.replaybox.core.sync

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.FavoriteEntity
import com.replaybox.core.google.DriveContent
import com.replaybox.core.google.DriveFile
import com.replaybox.core.google.EmailLookup
import com.replaybox.core.google.GoogleAccountState
import com.replaybox.core.google.GoogleFailure
import com.replaybox.core.google.GoogleResult
import com.replaybox.core.google.SyncDrive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The Synchro's runs against a fake Drive, a fake account and a fake merge, in virtual time:
 * transport paths, outcomes that never upload, backoff, sign-out, coalescing and the triggers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncOrchestratorTest {

    /** An in-memory `appDataFolder` with failure injection per call and optional gates to hold a call. */
    private class FakeDrive : SyncDrive {
        data class Stored(val id: String, var version: Long, var text: String)

        val files = mutableListOf<Stored>()
        val calls = mutableListOf<String>()
        val failures = ArrayDeque<Pair<String, GoogleFailure>>()
        val gates = HashMap<String, CompletableDeferred<Unit>>()
        var serverNow: Long? = null

        /** Runs as a call arrives (another device acting in between). */
        var onCall: (String) -> Unit = {}
        private var ids = 0

        /** The next call to [op] fails with [failure]. */
        fun failNext(op: String, failure: GoogleFailure) {
            failures.addLast(op to failure)
        }

        private suspend fun enter(op: String): GoogleResult.Err? {
            calls += op
            onCall(op)
            gates.remove(op)?.await()
            val i = failures.indexOfFirst { it.first == op }
            if (i < 0) return null
            val failure = failures.removeAt(i).second
            return GoogleResult.Err(failure, "$op: fake $failure")
        }

        override suspend fun find(): GoogleResult<DriveFile?> {
            enter("find")?.let { return it }
            return GoogleResult.Ok(files.firstOrNull()?.let { DriveFile(it.id, it.version, null) })
        }

        override suspend fun download(fileId: String): GoogleResult<DriveContent> {
            enter("download")?.let { return it }
            val file = files.firstOrNull { it.id == fileId } ?: return GoogleResult.Err(GoogleFailure.NOT_FOUND, "gone")
            return GoogleResult.Ok(DriveContent(DriveFile(file.id, file.version, null), file.text))
        }

        override suspend fun create(text: String): GoogleResult<DriveFile> {
            enter("create")?.let { return it }
            val file = Stored("f${++ids}", 1, text)
            files += file
            return GoogleResult.Ok(DriveFile(file.id, file.version, null))
        }

        override suspend fun update(fileId: String, text: String, expectedVersion: Long?): GoogleResult<DriveFile> {
            enter("update")?.let { return it }
            val file = files.firstOrNull { it.id == fileId } ?: return GoogleResult.Err(GoogleFailure.NOT_FOUND, "gone")
            if (expectedVersion != null && expectedVersion != file.version) return GoogleResult.Err(GoogleFailure.CONFLICT, "moved")
            file.text = text
            file.version++
            return GoogleResult.Ok(DriveFile(file.id, file.version, null))
        }

        override suspend fun clear(): GoogleResult<Int> {
            enter("clear")?.let { return it }
            val n = files.size
            files.clear()
            return GoogleResult.Ok(n)
        }

        override fun serverTime(): Long? = serverNow

        fun count(op: String) = calls.count { it == op }
    }

    private class FakeStatus : SyncStatusStore {
        override var lastSyncAt: Long? = null
        override var paused: Boolean = false
    }

    private data class MergeCall(val remote: String?, val serverNow: Long?)

    private val drive = FakeDrive()
    private val status = FakeStatus()
    private val account = MutableStateFlow<GoogleAccountState>(GoogleAccountState.SignedIn("a@example.invalid"))
    private val merges = mutableListOf<MergeCall>()

    /** Outcomes the fake merge answers in turn; then « merged, upload "doc" ». */
    private val outcomes = ArrayDeque<SyncOutcome>()
    private var local = "local-1"

    /** The next merge throws (a bug below the Synchro). */
    private var mergeThrows = false
    private var wallClock = 1_800_000_000_000L
    private var emailLookups = 0

    /** What the e-mail lookup does; counts in [emailLookups] first. */
    private var lookup: suspend () -> EmailLookup = { EmailLookup.Found }
    private var signIns = 0L
    private var signingIn = false
    private val logs = mutableListOf<String>()
    private lateinit var job: Job

    private fun TestScope.orchestrator(): SyncOrchestrator {
        job = Job()
        val scope = CoroutineScope(coroutineContext + job)
        return SyncOrchestrator(
            scope = scope,
            account = { account },
            drive = { drive },
            merge = { remote, serverNow ->
                merges += MergeCall(remote, serverNow)
                if (mergeThrows) {
                    mergeThrows = false
                    throw IllegalStateException("a database bug")
                }
                outcomes.removeFirstOrNull() ?: SyncOutcome.Merged("doc", LocalChanges(), stale = false)
            },
            localDocument = { local },
            status = status,
            lookUpMissingEmail = {
                emailLookups++
                lookup()
            },
            signInCount = { signIns },
            signingIn = { signingIn },
            clock = { wallClock },
            log = { logs += it },
        ).also { it.start() }
    }

    private fun TestScope.finish() {
        job.cancel()
    }

    @Test
    fun `no file yet creates it with this device's document`() = runTest {
        drive.serverNow = 1_799_999_999_000L
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(drive.calls).containsExactly("find", "create").inOrder()
        assertThat(merges).containsExactly(MergeCall(null, 1_799_999_999_000L))
        assertThat(drive.files.single().text).isEqualTo("doc")
        assertThat(sync.state.value.lastSyncAt).isEqualTo(wallClock)
        assertThat(status.lastSyncAt).isEqualTo(wallClock)
        assertThat(sync.state.value.problem).isNull()
        assertThat(sync.state.value.running).isFalse()
        finish()
    }

    @Test
    fun `an existing file is downloaded, merged and updated at the version read`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "remote")
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(drive.calls).containsExactly("find", "download", "update").inOrder()
        assertThat(merges.single().remote).isEqualTo("remote")
        assertThat(drive.files.single().version).isEqualTo(5)
        assertThat(drive.files.single().text).isEqualTo("doc")
        finish()
    }

    @Test
    fun `nothing to upload makes no write`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "remote")
        outcomes += SyncOutcome.Merged(upload = null, LocalChanges(), stale = false)
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(drive.calls).containsExactly("find", "download").inOrder()
        assertThat(sync.state.value.lastSyncAt).isEqualTo(wallClock)
        finish()
    }

    @Test
    fun `another device created the file first - its copy is merged and updated`() = runTest {
        drive.failNext("create", GoogleFailure.CONFLICT)
        drive.onCall = { if (it == "create") drive.files += FakeDrive.Stored("other", 2, "theirs") }
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(drive.calls).containsExactly("find", "create", "find", "download", "update").inOrder()
        assertThat(merges.map { it.remote }).containsExactly(null, "theirs").inOrder()
        assertThat(drive.files.single().text).isEqualTo("doc")
        assertThat(sync.state.value.problem).isNull()
        finish()
    }

    @Test
    fun `a write in between makes the update conflict - read, merge and write again`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "v4")
        drive.failNext("update", GoogleFailure.CONFLICT)
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(drive.count("download")).isEqualTo(2)
        assertThat(merges).hasSize(2)
        assertThat(drive.count("update")).isEqualTo(2)
        assertThat(drive.files.single().text).isEqualTo("doc")
        assertThat(sync.state.value.problem).isNull()
        finish()
    }

    @Test
    fun `endless conflicts stop after a bounded number of passes and retry later`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "v4")
        repeat(SyncOrchestrator.MAX_PASSES) { drive.failNext("update", GoogleFailure.CONFLICT) }
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()

        assertThat(drive.count("update")).isEqualTo(SyncOrchestrator.MAX_PASSES)
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.RETRY_LATER)
        assertThat(sync.state.value.lastSyncAt).isNull()

        advanceTimeBy(SyncOrchestrator.FIRST_BACKOFF_MS + 1)
        runCurrent()

        assertThat(drive.count("update")).isEqualTo(SyncOrchestrator.MAX_PASSES + 1)
        assertThat(sync.state.value.problem).isNull()
        finish()
    }

    @Test
    fun `a file cleared elsewhere after find is created again`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "v4")
        // Another device presses « Effacer les données synchronisées » between our find and download.
        drive.onCall = { if (it == "download") drive.files.clear() }
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(drive.calls).containsExactly("find", "download", "find", "create").inOrder()
        assertThat(merges.map { it.remote }).containsExactly(null)
        assertThat(drive.files.single().text).isEqualTo("doc")
        finish()
    }

    @Test
    fun `a file cleared elsewhere before the update is created again`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "v4")
        drive.onCall = { if (it == "update") drive.files.clear() }
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(drive.calls).containsExactly("find", "download", "update", "find", "create").inOrder()
        assertThat(merges.map { it.remote }).containsExactly("v4", null).inOrder()
        assertThat(drive.files.single().text).isEqualTo("doc")
        finish()
    }

    @Test
    fun `a newer, unreadable or clock-suspect outcome never uploads and is not retried on its own`() = runTest {
        val cases = listOf(
            SyncOutcome.RemoteTooNew(2) to SyncProblem.REMOTE_TOO_NEW,
            SyncOutcome.RemoteUnreadable("not json") to SyncProblem.REMOTE_UNREADABLE,
            SyncOutcome.ClockSuspect(0, "before this version was built") to SyncProblem.CLOCK_SUSPECT,
        )
        drive.files += FakeDrive.Stored("f9", 4, "remote")
        val sync = orchestrator()
        for ((outcome, problem) in cases) {
            drive.calls.clear()
            outcomes += outcome

            sync.request(SyncTrigger.FOREGROUND)
            advanceTimeBy(SyncOrchestrator.MAX_BACKOFF_MS * 4)
            runCurrent()

            assertThat(drive.calls).containsExactly("find", "download").inOrder()
            assertThat(sync.state.value.problem).isEqualTo(problem)
            assertThat(drive.files.single().text).isEqualTo("remote")
        }
        assertThat(sync.state.value.lastSyncAt).isNull()
        finish()
    }

    @Test
    fun `offline backs off, doubling, and a success resets the delay`() = runTest {
        repeat(3) { drive.failNext("find", GoogleFailure.OFFLINE) }
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(1)
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.OFFLINE)

        advanceTimeBy(SyncOrchestrator.FIRST_BACKOFF_MS - 1_000)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(1)
        advanceTimeBy(1_001)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(2) // after 30 s

        advanceTimeBy(2 * SyncOrchestrator.FIRST_BACKOFF_MS - 1_000)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(2)
        advanceTimeBy(1_001)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(3) // after 60 s more

        advanceTimeBy(4 * SyncOrchestrator.FIRST_BACKOFF_MS + 1)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(4) // after 120 s more: online again
        assertThat(sync.state.value.problem).isNull()
        assertThat(drive.files).hasSize(1)

        advanceTimeBy(SyncOrchestrator.MAX_BACKOFF_MS * 2)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(4) // no retry after a success
        finish()
    }

    @Test
    fun `a local change while a retry is scheduled waits for that retry`() = runTest {
        drive.failNext("find", GoogleFailure.OFFLINE)
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()

        local = "local-2"
        sync.request(SyncTrigger.LOCAL_CHANGE)
        advanceTimeBy(SyncOrchestrator.FIRST_BACKOFF_MS - 1_000)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(1)

        advanceTimeBy(1_001)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(2)
        finish()
    }

    @Test
    fun `Drive full, needs sign-in and missing Play services are shown and not retried on their own`() = runTest {
        val cases = listOf(
            GoogleFailure.DRIVE_FULL to SyncProblem.DRIVE_FULL,
            GoogleFailure.NEEDS_SIGN_IN to SyncProblem.NEEDS_SIGN_IN,
            GoogleFailure.PLAY_SERVICES_UNAVAILABLE to SyncProblem.PLAY_SERVICES_UNAVAILABLE,
        )
        val sync = orchestrator()
        for ((failure, problem) in cases) {
            drive.calls.clear()
            drive.failNext("create", failure)

            sync.request(SyncTrigger.FOREGROUND)
            advanceTimeBy(SyncOrchestrator.MAX_BACKOFF_MS * 4)
            runCurrent()

            assertThat(drive.calls).containsExactly("find", "create").inOrder()
            assertThat(sync.state.value.problem).isEqualTo(problem)
        }
        finish()
    }

    @Test
    fun `signing out mid-Sync cancels it before any write`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "remote")
        val sync = orchestrator()
        val gate = CompletableDeferred<Unit>()
        drive.gates["download"] = gate

        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()
        assertThat(sync.state.value.running).isTrue()
        account.value = GoogleAccountState.SignedOut
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(drive.calls).containsExactly("find", "download").inOrder()
        assertThat(merges).isEmpty()
        assertThat(drive.files.single().text).isEqualTo("remote")
        assertThat(sync.state.value.running).isFalse()
        assertThat(sync.state.value.lastSyncAt).isNull()

        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1) // signed out: nothing runs
        finish()
    }

    @Test
    fun `a sign-out after the merge stops the upload`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "remote")
        val sync = SyncOrchestrator(
            scope = CoroutineScope(coroutineContext + Job().also { job = it }),
            account = { account },
            drive = { drive },
            merge = { remote, now ->
                merges += MergeCall(remote, now)
                account.value = GoogleAccountState.SignedOut // signed out from Paramètres while merging
                SyncOutcome.Merged("doc", LocalChanges(), stale = false)
            },
            localDocument = { local },
            status = status,
        ).also { it.start() }

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(drive.count("update")).isEqualTo(0)
        assertThat(drive.files.single().text).isEqualTo("remote")
        finish()
    }

    @Test
    fun `triggers arriving during a Sync coalesce into one more run`() = runTest {
        val sync = orchestrator()
        val gate = CompletableDeferred<Unit>()
        drive.gates["find"] = gate

        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()
        repeat(3) { sync.request(SyncTrigger.MANUAL) }
        sync.request(SyncTrigger.FOREGROUND)
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(2)
        assertThat(merges).hasSize(2)
        finish()
    }

    @Test
    fun `local changes are debounced and skip the network when nothing changed since the last Sync`() = runTest {
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        drive.calls.clear()

        // The Sync's own Room writes echo as a local change: same document, no network.
        sync.request(SyncTrigger.LOCAL_CHANGE)
        advanceUntilIdle()
        assertThat(drive.calls).isEmpty()

        local = "local-2"
        sync.request(SyncTrigger.LOCAL_CHANGE)
        advanceTimeBy(SyncOrchestrator.LOCAL_DEBOUNCE_MS / 2)
        sync.request(SyncTrigger.LOCAL_CHANGE) // a second pin: the delay starts over
        advanceTimeBy(SyncOrchestrator.LOCAL_DEBOUNCE_MS - 1_000)
        runCurrent()
        assertThat(drive.calls).isEmpty()
        advanceTimeBy(1_001)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `nothing runs during playback, leaving the player syncs`() = runTest {
        val sync = orchestrator()
        sync.setPlaying(true)
        runCurrent()

        sync.request(SyncTrigger.FOREGROUND)
        local = "local-2"
        sync.request(SyncTrigger.LOCAL_CHANGE)
        advanceTimeBy(SyncOrchestrator.LOCAL_DEBOUNCE_MS * 3)
        runCurrent()
        assertThat(drive.calls).isEmpty()

        sync.setPlaying(false)
        advanceTimeBy(SyncOrchestrator.PLAYER_EXIT_DELAY_MS + 1)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(1)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `a stale merge syncs again soon`() = runTest {
        outcomes += SyncOutcome.Merged("doc", LocalChanges(), stale = true)
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()
        assertThat(merges).hasSize(1)
        advanceTimeBy(SyncOrchestrator.STALE_DELAY_MS + 1)
        runCurrent()

        assertThat(merges).hasSize(2)
        finish()
    }

    @Test
    fun `signing in syncs at once`() = runTest {
        account.value = GoogleAccountState.SignedOut
        val sync = orchestrator()
        runCurrent()
        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()
        assertThat(drive.calls).isEmpty()

        account.value = GoogleAccountState.SignedIn(null)
        advanceUntilIdle()

        assertThat(drive.calls).containsExactly("find", "create").inOrder()
        finish()
    }

    @Test
    fun `needs sign-in stops the Sync, a reconnection resumes it`() = runTest {
        val sync = orchestrator()
        runCurrent()
        account.value = GoogleAccountState.NeedsSignIn(null)
        runCurrent()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(drive.calls).isEmpty()

        account.value = GoogleAccountState.SignedIn(null)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `a reconnection makes one Sync though the sign-in flow asks again while it runs`() = runTest {
        // Seen on the box: the account watcher asks as the account turns signed in, then the
        // sign-in flow asks again once Drive's `about` answered, while the first Sync still runs.
        account.value = GoogleAccountState.NeedsSignIn("a@example.invalid")
        val sync = orchestrator()
        runCurrent()
        val held = CompletableDeferred<Unit>().also { drive.gates["find"] = it }

        account.value = GoogleAccountState.SignedIn("a@example.invalid")
        runCurrent()
        assertThat(sync.state.value.running).isTrue()
        sync.request(SyncTrigger.SIGNED_IN)
        held.complete(Unit)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `a first sign-in makes one Sync though the sign-in flow asks again after it finished`() = runTest {
        account.value = GoogleAccountState.SignedOut
        val sync = orchestrator()
        runCurrent()

        account.value = GoogleAccountState.SignedIn(null)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `the e-mail arriving after the sign-in does not make a second Sync`() = runTest {
        // Play services gave no e-mail: the account turns signed in without one, then Drive's
        // `about` fills it in, then the sign-in flow asks.
        account.value = GoogleAccountState.NeedsSignIn(null)
        val sync = orchestrator()
        runCurrent()
        val held = CompletableDeferred<Unit>().also { drive.gates["find"] = it }

        account.value = GoogleAccountState.SignedIn(null)
        runCurrent()
        account.value = GoogleAccountState.SignedIn("a@example.invalid")
        runCurrent()
        sync.request(SyncTrigger.SIGNED_IN)
        held.complete(Unit)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `a Sync that went through looks up an e-mail the sign-in could not read, and logs how it ended`() = runTest {
        account.value = GoogleAccountState.SignedIn(null)
        val sync = orchestrator()
        drive.failNext("find", GoogleFailure.OFFLINE)
        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()
        assertThat(emailLookups).isEqualTo(0)

        lookup = { EmailLookup.Http(403, GoogleFailure.NEEDS_SIGN_IN) }
        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(emailLookups).isEqualTo(1)
        assertThat(logs).contains("sync: e-mail lookup, HTTP 403 (NEEDS_SIGN_IN)")

        account.value = GoogleAccountState.SignedIn("a@example.invalid")
        runCurrent()
        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(emailLookups).isEqualTo(1)
        finish()
    }

    @Test
    fun `reconnecting an account that stayed signed in still syncs`() = runTest {
        // Drive refused the grant (DENIED) without the account turning NeedsSignIn: « Se reconnecter »
        // keeps the same SignedIn state, only the sign-in flow asks. The count stays here: the
        // NEEDS_SIGN_IN failure alone lets it through.
        val sync = orchestrator()
        runCurrent()
        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()
        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        drive.failNext("find", GoogleFailure.DENIED)
        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.NEEDS_SIGN_IN)

        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(3)
        assertThat(sync.state.value.problem).isNull()
        assertThat(logs).contains("sync: sign-in Sync already asked")
        finish()
    }

    @Test
    fun `signing in again after a sign-out syncs again`() = runTest {
        val sync = orchestrator()
        runCurrent()
        account.value = GoogleAccountState.SignedOut
        runCurrent()
        account.value = GoogleAccountState.SignedIn(null)
        advanceUntilIdle()
        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)

        account.value = GoogleAccountState.SignedOut
        runCurrent()
        account.value = GoogleAccountState.SignedIn(null)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(2)
        finish()
    }

    @Test
    fun `a trigger arriving during the sign-in Sync still runs one more`() = runTest {
        account.value = GoogleAccountState.SignedOut
        val sync = orchestrator()
        runCurrent()
        val held = CompletableDeferred<Unit>().also { drive.gates["find"] = it }
        account.value = GoogleAccountState.SignedIn(null)
        runCurrent()

        sync.request(SyncTrigger.MANUAL)
        held.complete(Unit)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(2)
        finish()
    }

    @Test
    fun `a first sign-in whose Sync failed does not sync again when the sign-in flow asks`() = runTest {
        // Drive's API still off: the watcher's Sync fails on SETUP, the flow's request would meet
        // the same answer a second later.
        account.value = GoogleAccountState.SignedOut
        val sync = orchestrator()
        runCurrent()
        drive.failNext("find", GoogleFailure.SETUP)

        signIns++
        account.value = GoogleAccountState.SignedIn(null)
        advanceUntilIdle()
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.SETUP)
        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `a sign-out and a sign-in the watcher saw as one change still sync`() = runTest {
        // StateFlow conflation: SignedIn(a), SignedOut, SignedIn(b) can reach the watcher as
        // SignedIn(a) then SignedIn(b). The sign-in count tells the new sign-in apart.
        val sync = orchestrator()
        runCurrent()
        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()

        signIns++
        account.value = GoogleAccountState.SignedIn("b@example.invalid")
        runCurrent()
        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(2)
        finish()
    }

    @Test
    fun `coming back from the account picker waits for the sign-in flow`() = runTest {
        // MainActivity.onStart asks before the picker's answer reaches the sign-in flow.
        val sync = orchestrator()
        drive.failNext("find", GoogleFailure.DENIED)
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.NEEDS_SIGN_IN)

        signingIn = true
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        signingIn = false
        signIns++
        sync.request(SyncTrigger.SIGNED_IN)
        advanceUntilIdle()

        assertThat(drive.count("find")).isEqualTo(2)
        assertThat(sync.state.value.problem).isNull()
        finish()
    }

    @Test
    fun `an e-mail arriving keeps the problem shown`() = runTest {
        account.value = GoogleAccountState.SignedIn(null)
        val sync = orchestrator()
        drive.failNext("find", GoogleFailure.DENIED)
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.NEEDS_SIGN_IN)

        account.value = GoogleAccountState.SignedIn("a@example.invalid")
        runCurrent()
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.NEEDS_SIGN_IN)

        account.value = GoogleAccountState.SignedIn("b@example.invalid")
        runCurrent()
        assertThat(sync.state.value.problem).isNull()
        finish()
    }

    @Test
    fun `a skipped e-mail lookup is not logged`() = runTest {
        account.value = GoogleAccountState.SignedIn(null)
        val sync = orchestrator()
        lookup = { EmailLookup.Skipped }

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(emailLookups).isEqualTo(1)
        assertThat(logs.filter { it.startsWith("sync: e-mail lookup") }).isEmpty()
        finish()
    }

    @Test
    fun `a failing e-mail lookup does not fail the Sync`() = runTest {
        account.value = GoogleAccountState.SignedIn(null)
        val sync = orchestrator()
        lookup = { throw IllegalStateException("a bug") }

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(emailLookups).isEqualTo(1)
        assertThat(sync.state.value.problem).isNull()
        assertThat(sync.state.value.lastSyncAt).isEqualTo(wallClock)
        assertThat(logs).contains("sync: e-mail lookup failed (IllegalStateException)")
        finish()
    }

    @Test
    fun `the e-mail lookup runs beside the next Sync, one at a time`() = runTest {
        account.value = GoogleAccountState.SignedIn(null)
        val sync = orchestrator()
        val held = CompletableDeferred<EmailLookup>()
        lookup = { held.await() }
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(emailLookups).isEqualTo(1)

        // The lookup is still waiting for Drive: the next Sync runs, and starts no second lookup.
        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(2)
        assertThat(emailLookups).isEqualTo(1)

        held.complete(EmailLookup.Offline)
        advanceUntilIdle()
        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(emailLookups).isEqualTo(2)
        finish()
    }

    @Test
    fun `a sign-out cancels a running e-mail lookup`() = runTest {
        account.value = GoogleAccountState.SignedIn(null)
        val sync = orchestrator()
        var cancelled = false
        lookup = {
            try {
                CompletableDeferred<EmailLookup>().await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw e
            }
        }
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(emailLookups).isEqualTo(1)

        account.value = GoogleAccountState.SignedOut
        advanceUntilIdle()
        assertThat(cancelled).isTrue()
        finish()
    }

    @Test
    fun `no e-mail lookup after a Sync the sign-out cut short`() = runTest {
        account.value = GoogleAccountState.SignedIn(null)
        val sync = orchestrator()
        runCurrent()
        val held = CompletableDeferred<Unit>().also { drive.gates["find"] = it }
        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()

        account.value = GoogleAccountState.SignedOut
        runCurrent()
        held.complete(Unit)
        advanceUntilIdle()

        assertThat(emailLookups).isEqualTo(0)
        finish()
    }

    @Test
    fun `clearing the remote pauses this device until a manual Sync`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "remote")
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(sync.clearRemote()).isEqualTo(GoogleResult.Ok(1))
        assertThat(drive.files).isEmpty()
        assertThat(sync.state.value.paused).isTrue()
        assertThat(status.paused).isTrue()
        drive.calls.clear()

        sync.request(SyncTrigger.FOREGROUND)
        local = "local-2"
        sync.request(SyncTrigger.LOCAL_CHANGE)
        advanceUntilIdle()
        assertThat(drive.calls).isEmpty()

        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(drive.calls).containsExactly("find", "create").inOrder()
        assertThat(sync.state.value.paused).isFalse()
        assertThat(status.paused).isFalse()
        finish()
    }

    @Test
    fun `a failed clear does not pause`() = runTest {
        drive.failNext("clear", GoogleFailure.OFFLINE)
        val sync = orchestrator()
        runCurrent()

        val result = sync.clearRemote()

        assertThat((result as GoogleResult.Err).failure).isEqualTo(GoogleFailure.OFFLINE)
        assertThat(sync.state.value.paused).isFalse()
        finish()
    }

    @Test
    fun `the pause and the last Sync time survive a restart, a sign-out forgets them`() = runTest {
        status.lastSyncAt = 42L
        status.paused = true
        val sync = orchestrator()
        runCurrent()
        assertThat(sync.state.value.lastSyncAt).isEqualTo(42L)
        assertThat(sync.state.value.paused).isTrue()

        account.value = GoogleAccountState.SignedOut
        runCurrent()

        assertThat(sync.state.value.paused).isFalse()
        assertThat(sync.state.value.lastSyncAt).isNull()
        assertThat(status.lastSyncAt).isNull()
        finish()
    }

    @Test
    fun `the first Sync waits until the app is ready`() = runTest {
        val ready = CompletableDeferred<Unit>()
        val sync = SyncOrchestrator(
            scope = CoroutineScope(coroutineContext + Job().also { job = it }),
            account = { account },
            drive = { drive },
            merge = { _, _ -> SyncOutcome.Merged("doc", LocalChanges(), stale = false) },
            localDocument = { local },
            status = status,
            ready = { ready.await() },
        ).also { it.start() }

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(drive.calls).isEmpty()

        ready.complete(Unit)
        advanceUntilIdle()
        assertThat(drive.calls).containsExactly("find", "create").inOrder()
        finish()
    }

    @Test
    fun `a local write landing during a Sync is still sent by the next local change`() = runTest {
        // The Progression moves while the file is written: the document after the Sync is not the one it sent.
        drive.onCall = { if (it == "create") local = "local-2" }
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        drive.calls.clear()
        drive.onCall = {}

        sync.request(SyncTrigger.LOCAL_CHANGE)
        advanceTimeBy(SyncOrchestrator.LOCAL_DEBOUNCE_MS + 1)
        runCurrent()

        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `a merge that wrote rows here does not let the next local change skip the network`() = runTest {
        outcomes += SyncOutcome.Merged("doc", LocalChanges(favorites = listOf(Change(null, FavoriteEntity("foyer", "s1", 1, 1)))), stale = false)
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        drive.calls.clear()

        sync.request(SyncTrigger.LOCAL_CHANGE)
        advanceTimeBy(SyncOrchestrator.LOCAL_DEBOUNCE_MS + 1)
        runCurrent()

        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `stopping playback waits for the player's last Progression write`() = runTest {
        val sync = orchestrator()
        sync.setPlaying(true)
        runCurrent()
        sync.request(SyncTrigger.FOREGROUND) // asked during playback: waits
        runCurrent()
        assertThat(drive.calls).isEmpty()

        sync.setPlaying(false)
        runCurrent()
        assertThat(drive.calls).isEmpty()

        advanceTimeBy(SyncOrchestrator.PLAYER_EXIT_DELAY_MS + 1)
        runCurrent()
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `an exception during a Sync is a failure retried later, not a crash`() = runTest {
        mergeThrows = true
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        runCurrent()
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.RETRY_LATER)
        assertThat(sync.state.value.running).isFalse()
        assertThat(job.isActive).isTrue()

        sync.request(SyncTrigger.MANUAL)
        runCurrent()
        assertThat(drive.calls).contains("create")
        assertThat(sync.state.value.problem).isNull()
        finish()
    }

    @Test
    fun `a clear left behind by its page still ends, and pauses only once Drive answered`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "remote")
        val sync = orchestrator()
        runCurrent()
        val gate = CompletableDeferred<Unit>().also { drive.gates["clear"] = it }

        val page = launch { sync.clearRemote() }
        runCurrent()
        assertThat(sync.state.value.paused).isFalse() // nothing cleared yet
        page.cancel() // Back, or the page went away

        gate.complete(Unit)
        runCurrent()
        assertThat(drive.files).isEmpty()
        assertThat(sync.state.value.paused).isTrue()
        assertThat(status.paused).isTrue()
        finish()
    }

    @Test
    fun `a manual Sync asked during a clear does not undo it`() = runTest {
        drive.files += FakeDrive.Stored("f9", 4, "remote")
        val sync = orchestrator()
        runCurrent()
        val gate = CompletableDeferred<Unit>().also { drive.gates["clear"] = it }

        val cleared = async { sync.clearRemote() }
        runCurrent()
        sync.request(SyncTrigger.MANUAL)
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(cleared.await()).isEqualTo(GoogleResult.Ok(1))
        assertThat(drive.files).isEmpty()
        assertThat(drive.calls).doesNotContain("create")
        assertThat(sync.state.value.paused).isTrue()
        finish()
    }

    @Test
    fun `stale merges in a row re-run a bounded number of times, then wait for an ordinary trigger`() = runTest {
        repeat(10) { outcomes += SyncOutcome.Merged("doc", LocalChanges(), stale = true) }
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(merges).hasSize(1 + SyncOrchestrator.MAX_STALE_RUNS)

        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(merges).hasSize(2 * (1 + SyncOrchestrator.MAX_STALE_RUNS))
        finish()
    }

    @Test
    fun `stopping playback reads Drive even when nothing changed here`() = runTest {
        // Another device's racing write may have replaced ours: the next stop heals it.
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        drive.calls.clear()

        sync.setPlaying(true)
        runCurrent()
        sync.setPlaying(false)
        advanceTimeBy(SyncOrchestrator.PLAYER_EXIT_DELAY_MS + 1)
        runCurrent()

        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `coming back within a minute of a Sync reads nothing, later it does`() = runTest {
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        drive.calls.clear()

        wallClock += 30_000
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(drive.calls).isEmpty()

        wallClock += SyncOrchestrator.FOREGROUND_FRESH_MS
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `coming back after a failed Sync tries again at once`() = runTest {
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        drive.failNext("find", GoogleFailure.DRIVE_FULL)
        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        drive.calls.clear()

        wallClock += 10_000
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `after a failure only the user fixes, local changes wait for a return or a manual Sync`() = runTest {
        outcomes += SyncOutcome.RemoteTooNew(99)
        val sync = orchestrator()
        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.REMOTE_TOO_NEW)
        drive.calls.clear()

        local = "local-2"
        sync.request(SyncTrigger.LOCAL_CHANGE)
        sync.setPlaying(true)
        runCurrent()
        sync.setPlaying(false)
        advanceUntilIdle()
        assertThat(drive.calls).isEmpty()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        assertThat(sync.state.value.problem).isNull()

        // Healed: local changes sync again.
        drive.calls.clear()
        local = "local-3"
        sync.request(SyncTrigger.LOCAL_CHANGE)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `the old package never syncs once its data moved to the new one`() = runTest {
        var moved = false
        val sync = SyncOrchestrator(
            scope = CoroutineScope(coroutineContext + Job().also { job = it }),
            account = { account },
            drive = { drive },
            merge = { _, _ -> SyncOutcome.Merged("doc", LocalChanges(), stale = false) },
            localDocument = { local },
            status = status,
            retired = { moved },
        ).also { it.start() }

        moved = true
        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(drive.calls).isEmpty()

        moved = false
        sync.request(SyncTrigger.MANUAL)
        advanceUntilIdle()
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }

    @Test
    fun `a setup problem is shown and not retried every 30 s`() = runTest {
        drive.failNext("find", GoogleFailure.SETUP)
        val sync = orchestrator()

        sync.request(SyncTrigger.FOREGROUND)
        advanceUntilIdle()

        assertThat(sync.state.value.problem).isEqualTo(SyncProblem.SETUP)
        assertThat(drive.count("find")).isEqualTo(1)
        finish()
    }
}

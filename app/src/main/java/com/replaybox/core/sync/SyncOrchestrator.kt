package com.replaybox.core.sync

import com.replaybox.core.google.EmailLookup
import com.replaybox.core.google.GoogleAccountState
import com.replaybox.core.google.GoogleFailure
import com.replaybox.core.google.GoogleResult
import com.replaybox.core.google.SyncDrive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** What asks for a Sync (SPEC « Synchro : déclencheurs »). */
enum class SyncTrigger {
    /** The app came to the foreground: the cold start and every return. */
    FOREGROUND,

    /** A Profile, a setting, a Progression, a pin or a dismissal was written here: runs [SyncOrchestrator.LOCAL_DEBOUNCE_MS] later. */
    LOCAL_CHANGE,

    /** Playback stopped (pause, Home, standby, the player closed): runs [SyncOrchestrator.PLAYER_EXIT_DELAY_MS] later (its last Progression write lands first). */
    PLAYER_EXIT,

    /**
     * The account just signed in (first connection, or after « reconnect »). Asked twice per sign-in
     * (the account watcher, then the sign-in flow), only by the sign-in flow on a reconnect of an
     * account that stayed signed in: one Sync per sign-in, see [SyncOrchestrator.request].
     */
    SIGNED_IN,

    /** A merge skipped a change for a newer local write: runs [SyncOrchestrator.STALE_DELAY_MS] later to send it. */
    STALE,

    /** The backoff after a failure ran out. */
    RETRY,

    /** « Synchroniser maintenant »: also resumes a Sync paused by « Effacer les données synchronisées ». */
    MANUAL,
}

/** Why the last Sync did not finish; Paramètres > Synchronisation words it. */
enum class SyncProblem {
    /** No network: retried with backoff, local writes wait in Room. */
    OFFLINE,

    /** Google busy, an unexpected answer, or too many conflicting writes in a row: retried with backoff. */
    RETRY_LATER,

    /** The user's Drive is full: the user frees space, the next trigger tries again. */
    DRIVE_FULL,

    /** Google refused the grant: sign in again. */
    NEEDS_SIGN_IN,

    /** Play services can't run here. */
    PLAY_SERVICES_UNAVAILABLE,

    /** Replaybox isn't set up with Google (no OAuth client for the build, Drive API off): not the account. */
    SETUP,

    /** The file was written by a newer Replaybox: update the app; the file is never overwritten. */
    REMOTE_TOO_NEW,

    /** The file is not a Sync document: « Effacer les données synchronisées » starts over from this device. */
    REMOTE_UNREADABLE,

    /** This device's clock is off: fix the date and time. Nothing written either way. */
    CLOCK_SUSPECT,
}

/**
 * What Paramètres shows. [account] is null until the account was read (off the main thread).
 * [lastSyncAt] is this device's wall time of the last Sync that finished. [paused] after « Effacer
 * les données synchronisées », until « Synchroniser maintenant ».
 */
data class SyncState(
    val account: GoogleAccountState? = null,
    val running: Boolean = false,
    val lastSyncAt: Long? = null,
    val problem: SyncProblem? = null,
    val paused: Boolean = false,
)

/** What outlives the process: the last Sync time and the pause. SharedPreferences in the app. */
interface SyncStatusStore {
    var lastSyncAt: Long?
    var paused: Boolean
}

/**
 * Runs the Synchro (ADR 0003): reads the single file of the user's Drive `appDataFolder`, merges it
 * with this device ([merge], the [Syncer]) and writes the result back, when a [SyncTrigger] asks.
 *
 * - One Sync at a time; triggers arriving meanwhile coalesce into one more run after it.
 * - One Sync per sign-in ([signInCount]): [SyncTrigger.SIGNED_IN] comes from the account turning
 *   signed in and from the sign-in flow once it ends; the second is dropped, even after a failed
 *   Sync, except [SyncProblem.NEEDS_SIGN_IN] (« Se reconnecter » on an account that stayed signed in).
 * - [SyncTrigger.FOREGROUND] is skipped while the sign-in flow runs ([signingIn]): back from the
 *   account picker, its own [SyncTrigger.SIGNED_IN] follows.
 * - Nothing runs while the player is on screen ([setPlaying]); leaving it runs one Sync.
 * - [SyncTrigger.LOCAL_CHANGE] is debounced, and skips the network when this device's document
 *   ([localDocument]) is still the one the last Sync left: the Sync's own Room writes echo here.
 * - Offline or Google busy: backoff from [FIRST_BACKOFF_MS] doubling to [MAX_BACKOFF_MS]; local
 *   writes are in Room already, the next Sync sends them. Never an upload after
 *   [SyncOutcome.RemoteTooNew], [SyncOutcome.RemoteUnreadable] or [SyncOutcome.ClockSuspect].
 * - After a Sync that went through on an account signed in without an e-mail (Drive's `about`
 *   failed at sign-in), [lookUpMissingEmail] runs beside the Syncs (not under [runLock]), one at a
 *   time, so Paramètres > Synchronisation shows it without a reconnect. A sign-out cancels it.
 * - A sign-out cancels the running Sync (a merge is one Room transaction: applied whole or not
 *   at all) and no Drive write starts once signed out.
 *
 * Nothing here runs on the main thread: [scope] is the app's IO scope. [account] and [drive] are
 * read on first use (the account reads the Keystore).
 */
class SyncOrchestrator(
    private val scope: CoroutineScope,
    private val account: () -> StateFlow<GoogleAccountState>,
    private val drive: () -> SyncDrive,
    private val merge: suspend (remote: String?, serverNow: Long?) -> SyncOutcome,
    private val localDocument: suspend () -> String,
    private val status: SyncStatusStore,
    /** Awaited before the first Sync: the Profiles are loaded (after the local handoff, when there is one). */
    private val ready: suspend () -> Unit = {},
    /**
     * True when this copy must not sync at all: com.replaybox once its data moved to the new
     * package (SPEC « Transfert local »), which owns the Synchro from then on. Read off the main thread.
     */
    private val retired: () -> Boolean = { false },
    /**
     * Reads the account's e-mail when the sign-in could not
     * ([com.replaybox.core.google.GoogleAccount.lookUpMissingEmail]); its outcome is logged.
     */
    private val lookUpMissingEmail: suspend () -> EmailLookup = { EmailLookup.Skipped },
    /**
     * Sign-ins so far ([com.replaybox.core.google.GoogleAccount.signInCount]): tells a sign-in from
     * the next one where [account] cannot (a reconnect that stays signed in, a conflated sign-out).
     */
    private val signInCount: () -> Long = { 0L },
    /** The sign-in flow runs (« Se connecter avec Google » until Play services answered). */
    private val signingIn: () -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = {},
) {
    private val mutableState = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = mutableState.asStateFlow()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val accountKnown = CompletableDeferred<Unit>()

    /** Held by a Sync and by [clearRemote]: a clear never interleaves with a write. */
    private val runLock = Mutex()

    // Guarded by `this`.
    private var wanted = false
    private var fullWanted = false
    private var playing = false
    private var failures = 0
    private var staleRuns = 0

    /**
     * The [signInCount] whose [SyncTrigger.SIGNED_IN] Sync was asked: a second one would read and
     * write the same file again a second later. Reset when the account turns signed in or out, and
     * by a [SyncProblem.NEEDS_SIGN_IN] failure (« Se reconnecter » must sync even if the count
     * stayed). With [signInCount] wired both resets are redundant: a safety net kept on purpose,
     * and what keeps the default count (always 0) correct.
     */
    private var signInAsked: Long? = null

    /** A [lookUpMissingEmail] runs: never two at once. */
    private val lookingUp = AtomicBoolean(false)
    private var lookupJob: Job? = null

    /** The last Sync went through: [work] looks up a missing e-mail once it ended. */
    private var emailCheckDue = false

    /**
     * The last Sync failed on something only the user fixes (Drive full, a newer Replaybox, the
     * clock…): local writes and playback stops don't ask again, the next return to the app or
     * « Synchroniser maintenant » does.
     */
    private var stopped = false

    /** [clock] time of the last Sync that finished in this process; a cold start has none. */
    private var lastDoneAt: Long? = null
    private var runJob: Job? = null
    private var retryJob: Job? = null
    private val delayed = HashMap<SyncTrigger, Job>()

    /** This device's document right after the last Sync that finished (memory only). */
    @Volatile
    private var fingerprint: String? = null

    private var started = false

    /** Last guard: nothing the Synchro does may crash the app (a FOREGROUND each start would loop). */
    private val crashGuard = CoroutineExceptionHandler { _, e -> log("sync: uncaught ${e::class.java.simpleName}") }

    /** Starts the worker and the account watcher; idempotent. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch(crashGuard) {
            val stored = Pair(status.lastSyncAt, status.paused)
            mutableState.update { it.copy(lastSyncAt = stored.first, paused = stored.second) }
            watchAccount()
        }
        scope.launch(crashGuard) { work() }
    }

    /** Asks for a Sync; cheap, any thread. Ignored when signed out or paused (unless [SyncTrigger.MANUAL]). */
    fun request(trigger: SyncTrigger) {
        val known = mutableState.value.account
        if (known != null && known !is GoogleAccountState.SignedIn) return
        if (trigger == SyncTrigger.MANUAL && mutableState.value.paused) setPaused(false)
        if (mutableState.value.paused) return
        if (trigger in QUIET_TRIGGERS && synchronized(this) { stopped }) return
        if (trigger == SyncTrigger.SIGNED_IN) {
            val count = signInCount()
            val covered = synchronized(this) { (signInAsked == count).also { signInAsked = count } }
            if (covered) {
                log("sync: sign-in Sync already asked")
                return
            }
        }
        when (trigger) {
            SyncTrigger.LOCAL_CHANGE -> synchronized(this) {
                // A retry is scheduled: it carries this change, no extra attempt while offline.
                if (retryJob?.isActive == true) return
                later(trigger, LOCAL_DEBOUNCE_MS, full = false)
            }
            // Full, not skipped on an unchanged document: Drive has no write precondition, so a
            // write lost to another device's race heals here, at the next stop, not much later.
            SyncTrigger.PLAYER_EXIT -> later(trigger, PLAYER_EXIT_DELAY_MS, full = true)
            SyncTrigger.STALE -> later(trigger, STALE_DELAY_MS, full = true)
            // Back from the player's settings or a notification shade: the last Sync is a few
            // seconds old, no need to read Drive again. Back from the account picker: the sign-in
            // flow asks for its own once Play services answered.
            SyncTrigger.FOREGROUND -> if (!recentlyDone() && !signingIn()) now(full = true)
            else -> now(full = true)
        }
    }

    /**
     * A video plays: no Sync starts until it stops (pause, Home, standby, leaving the player).
     * Stopping asks for one [PLAYER_EXIT_DELAY_MS] later, never at once: the player's last
     * Progression write lands first. A Sync asked during playback waits for that one.
     */
    fun setPlaying(on: Boolean) {
        synchronized(this) { playing = on }
        if (!on) request(SyncTrigger.PLAYER_EXIT)
    }

    /**
     * « Effacer les données synchronisées »: deletes every copy of the file in Drive. This device
     * then pauses its Sync (it would write its data back at once) until [SyncTrigger.MANUAL]; other
     * signed-in devices write theirs at their next Sync. Local data is untouched. Waits for a
     * running Sync to end first. On a failure nothing is paused.
     *
     * Runs on [scope]: leaving the page mid-clear doesn't cancel it. The pause is set under
     * [runLock], once Drive answered: a Sync queued meanwhile (« Synchroniser maintenant ») finds
     * it and writes nothing, and a clear that never finished leaves no pause behind.
     */
    suspend fun clearRemote(): GoogleResult<Int> = scope.async {
        cancelScheduled()
        val result = runLock.withLock {
            drive().clear().also { if (it is GoogleResult.Ok) setPaused(true) }
        }
        when (result) {
            is GoogleResult.Ok -> {
                fingerprint = null
                mutableState.update { it.copy(problem = null, lastSyncAt = null) }
                status.lastSyncAt = null
                log("sync: remote cleared (${result.value} file(s))")
            }
            is GoogleResult.Err -> log("sync: clear failed, ${result.message}")
        }
        result
    }.await()

    private suspend fun watchAccount() {
        accountFlow.collect { next ->
            val before = mutableState.value.account
            // Before the state moves: the sign-in flow may ask as soon as it reads signed in. Not
            // when only the e-mail arrives (Drive's `about`, read after the sign-in was saved).
            if ((next is GoogleAccountState.SignedIn) != (before is GoogleAccountState.SignedIn)) {
                synchronized(this) { signInAsked = null }
            }
            // The problem stays too when only the e-mail arrived: it says nothing about Drive.
            val kept = before != null && sameAccount(before, next)
            mutableState.update { it.copy(account = next, problem = if (kept) it.problem else null) }
            accountKnown.complete(Unit)
            if (next !is GoogleAccountState.SignedIn) {
                synchronized(this) { runJob }?.cancel()
                synchronized(this) { lookupJob }?.cancel()
                cancelScheduled()
                synchronized(this) {
                    failures = 0
                    stopped = false
                    lastDoneAt = null
                }
                if (next is GoogleAccountState.SignedOut && before != null && before !is GoogleAccountState.SignedOut) {
                    // Signed out: local data stays; the next sign-in starts afresh.
                    fingerprint = null
                    status.lastSyncAt = null
                    setPaused(false)
                    mutableState.update { it.copy(lastSyncAt = null) }
                }
            } else if (before != null && before !is GoogleAccountState.SignedIn) {
                setPaused(false)
                request(SyncTrigger.SIGNED_IN)
            }
        }
    }

    private suspend fun work() {
        accountKnown.await()
        ready()
        for (signal in wake) {
            while (true) {
                val full = synchronized(this) {
                    if (!wanted || playing) return@synchronized null
                    wanted = false
                    fullWanted.also { fullWanted = false }
                } ?: break
                val job = scope.launch(crashGuard) { runLock.withLock { runOnce(full) } }
                synchronized(this) { runJob = job }
                job.join()
                val emailDue = synchronized(this) {
                    if (runJob === job) runJob = null
                    emailCheckDue.also { emailCheckDue = false }
                }
                if (job.isCancelled) mutableState.update { it.copy(running = false) }
                if (emailDue && !job.isCancelled) lookUpEmailIfMissing()
            }
        }
    }

    /**
     * Drive answered a Sync: read the e-mail the sign-in could not (its `about` failed). Outside
     * [runLock], so the next Sync does not wait for it; one at a time.
     */
    private fun lookUpEmailIfMissing() {
        val current = accountFlow.value
        if (current !is GoogleAccountState.SignedIn || current.email != null) return
        if (!lookingUp.compareAndSet(false, true)) return
        val job = scope.launch(crashGuard) {
            try {
                val outcome = lookUpMissingEmail()
                if (outcome != EmailLookup.Skipped) log("sync: e-mail lookup, $outcome")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("sync: e-mail lookup failed (${e::class.java.simpleName})")
            }
        }
        // Also when cancelled before it started (its finally would not run). A lookup cancelled
        // inside OkHttp's blocking execute() completes only when the call ends (up to ~45 s of
        // timeouts) and holds the flag until then: harmless, the next Sync looks up again.
        job.invokeOnCompletion { lookingUp.set(false) }
        synchronized(this) { lookupJob = job }
        // A sign-out that landed meanwhile: its watcher may have missed this job.
        if (!signedIn()) job.cancel()
    }

    private fun now(full: Boolean) {
        synchronized(this) {
            wanted = true
            if (full) fullWanted = true
        }
        wake.trySend(Unit)
    }

    private fun later(trigger: SyncTrigger, delayMs: Long, full: Boolean) {
        synchronized(this) {
            delayed.remove(trigger)?.cancel()
            delayed[trigger] = scope.launch(crashGuard) {
                delay(delayMs)
                synchronized(this@SyncOrchestrator) { delayed.remove(trigger) }
                now(full)
            }
        }
    }

    private fun cancelScheduled() {
        synchronized(this) {
            delayed.values.forEach { it.cancel() }
            delayed.clear()
            retryJob?.cancel()
            retryJob = null
            wanted = false
            fullWanted = false
        }
    }

    private fun recentlyDone(): Boolean {
        val at = synchronized(this) { lastDoneAt } ?: return false
        val age = clock() - at
        return mutableState.value.problem == null && age in 0 until FOREGROUND_FRESH_MS
    }

    private fun setPaused(paused: Boolean) {
        if (mutableState.value.paused == paused) return
        status.paused = paused
        mutableState.update { it.copy(paused = paused) }
    }

    /** Same state, or only its e-mail arrived (Drive's `about` after the sign-in was saved). */
    private fun sameAccount(before: GoogleAccountState, next: GoogleAccountState): Boolean = when {
        before == next -> true
        before is GoogleAccountState.SignedIn && next is GoogleAccountState.SignedIn -> before.email == null
        before is GoogleAccountState.NeedsSignIn && next is GoogleAccountState.NeedsSignIn -> before.email == null
        else -> false
    }

    /** Read from the account itself, not [state]: a sign-out lands here before its watcher runs. */
    private fun signedIn(): Boolean = accountFlow.value is GoogleAccountState.SignedIn

    private val accountFlow: StateFlow<GoogleAccountState> by lazy { account() }

    /** One Sync, under [runLock]. An exception (a database or codec bug) is a failure retried later, never a crash. */
    private suspend fun runOnce(full: Boolean) {
        if (!signedIn() || mutableState.value.paused) return
        if (runCatching(retired).getOrDefault(false)) return
        val result = try {
            if (!full && fingerprint != null && localDocument() == fingerprint) return
            mutableState.update { it.copy(running = true) }
            transfer()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Pass.Failed(SyncProblem.RETRY_LATER, retry = true, "unexpected ${e::class.java.simpleName}")
        } finally {
            mutableState.update { it.copy(running = false) }
        }
        when (result) {
            is Pass.Done -> {
                val at = clock()
                status.lastSyncAt = at
                // The document the merge read, not one read now: a write landing during the Sync
                // must still look new to the next LOCAL_CHANGE. A merge that wrote rows here
                // changed the document, so no fingerprint until the next Sync.
                fingerprint = result.localBefore.takeIf { result.applied == 0 }
                synchronized(this) {
                    failures = 0
                    stopped = false
                    lastDoneAt = at
                    retryJob?.cancel()
                    retryJob = null
                }
                mutableState.update { it.copy(lastSyncAt = at, problem = null) }
                log("sync: done (uploaded=${result.uploaded}, applied=${result.applied}, stale=${result.stale})")
                // A device that keeps writing during every merge (a Progression every 5 s) would
                // loop here: after MAX_STALE_RUNS in a row, the next ordinary trigger sends it.
                val again = synchronized(this) {
                    staleRuns = if (result.stale && staleRuns < MAX_STALE_RUNS) staleRuns + 1 else 0
                    staleRuns > 0
                }
                if (again) request(SyncTrigger.STALE)
                synchronized(this) { emailCheckDue = true }
            }
            is Pass.Failed -> {
                synchronized(this) {
                    stopped = !result.retry
                    // « Se reconnecter » shows for this problem only: its SIGNED_IN must run. Any
                    // other failure would only meet the same answer a second later.
                    if (result.problem == SyncProblem.NEEDS_SIGN_IN) signInAsked = null
                }
                mutableState.update { it.copy(problem = result.problem) }
                log("sync: ${result.problem}, ${result.message}")
                if (result.retry) scheduleRetry()
            }
            Pass.SignedOut -> Unit
        }
    }

    private fun scheduleRetry() {
        synchronized(this) {
            failures++
            val wait = (FIRST_BACKOFF_MS shl (failures - 1).coerceAtMost(BACKOFF_STEPS)).coerceAtMost(MAX_BACKOFF_MS)
            retryJob?.cancel()
            retryJob = scope.launch(crashGuard) {
                delay(wait)
                synchronized(this@SyncOrchestrator) { retryJob = null }
                request(SyncTrigger.RETRY)
            }
        }
    }

    private sealed interface Pass {
        /** [localBefore]: this device's document read just before the merge. */
        data class Done(val uploaded: Boolean, val applied: Int, val stale: Boolean, val localBefore: String) : Pass
        data class Failed(val problem: SyncProblem, val retry: Boolean, val message: String) : Pass
        object SignedOut : Pass
    }

    /**
     * Download, merge, upload. Starts over when another device wrote in between (CONFLICT) or
     * cleared the file (NOT_FOUND), at most [MAX_PASSES] times.
     */
    private suspend fun transfer(): Pass {
        val drive = drive()
        repeat(MAX_PASSES) {
            if (!signedIn()) return Pass.SignedOut
            val found = when (val f = drive.find()) {
                is GoogleResult.Err -> return failed(f)
                is GoogleResult.Ok -> f.value
            }
            val content = found?.let { file ->
                when (val d = drive.download(file.id)) {
                    is GoogleResult.Err -> if (d.failure == GoogleFailure.NOT_FOUND) return@repeat else return failed(d)
                    is GoogleResult.Ok -> d.value
                }
            }
            val before = localDocument()
            val merged = when (val outcome = merge(content?.text, drive.serverTime())) {
                is SyncOutcome.Merged -> outcome
                is SyncOutcome.RemoteTooNew ->
                    return Pass.Failed(SyncProblem.REMOTE_TOO_NEW, retry = false, "remote format ${outcome.format}")
                is SyncOutcome.RemoteUnreadable ->
                    return Pass.Failed(SyncProblem.REMOTE_UNREADABLE, retry = false, outcome.reason)
                is SyncOutcome.ClockSuspect ->
                    return Pass.Failed(SyncProblem.CLOCK_SUSPECT, retry = false, outcome.reason)
            }
            val applied = merged.applied.count()
            val upload = merged.upload ?: return Pass.Done(uploaded = false, applied, merged.stale, before)
            if (!signedIn()) return Pass.SignedOut
            val written = if (content == null) drive.create(upload) else drive.update(content.file.id, upload, content.file.version)
            when (written) {
                is GoogleResult.Ok -> return Pass.Done(uploaded = true, applied, merged.stale, before)
                is GoogleResult.Err -> when (written.failure) {
                    GoogleFailure.CONFLICT, GoogleFailure.NOT_FOUND -> log("sync: ${written.message}, merging again")
                    else -> return failed(written)
                }
            }
        }
        return Pass.Failed(SyncProblem.RETRY_LATER, retry = true, "still conflicting after $MAX_PASSES passes")
    }

    private fun failed(err: GoogleResult.Err): Pass.Failed = when (err.failure) {
        GoogleFailure.OFFLINE -> Pass.Failed(SyncProblem.OFFLINE, retry = true, err.message)
        GoogleFailure.DRIVE_FULL -> Pass.Failed(SyncProblem.DRIVE_FULL, retry = false, err.message)
        GoogleFailure.NEEDS_SIGN_IN, GoogleFailure.DENIED -> Pass.Failed(SyncProblem.NEEDS_SIGN_IN, retry = false, err.message)
        GoogleFailure.PLAY_SERVICES_UNAVAILABLE -> Pass.Failed(SyncProblem.PLAY_SERVICES_UNAVAILABLE, retry = false, err.message)
        GoogleFailure.SETUP -> Pass.Failed(SyncProblem.SETUP, retry = false, err.message)
        GoogleFailure.RETRY_LATER, GoogleFailure.SERVICE, GoogleFailure.NOT_FOUND, GoogleFailure.CONFLICT ->
            Pass.Failed(SyncProblem.RETRY_LATER, retry = true, err.message)
    }

    companion object {
        /** A burst of local writes (a pin, then another) makes one Sync. */
        const val LOCAL_DEBOUNCE_MS = 30_000L

        /** The player's last Progression write lands before the Sync reads the database. */
        const val PLAYER_EXIT_DELAY_MS = 2_000L

        const val STALE_DELAY_MS = 5_000L

        /** Triggers ignored while [stopped]: they would only meet the same failure again. */
        private val QUIET_TRIGGERS = setOf(SyncTrigger.LOCAL_CHANGE, SyncTrigger.PLAYER_EXIT, SyncTrigger.STALE)

        /** A [SyncTrigger.FOREGROUND] this soon after a Sync that finished reads nothing. */
        const val FOREGROUND_FRESH_MS = 60_000L

        /** [SyncTrigger.STALE] runs in a row at most. */
        const val MAX_STALE_RUNS = 3

        const val FIRST_BACKOFF_MS = 30_000L
        const val MAX_BACKOFF_MS = 30 * 60_000L
        private const val BACKOFF_STEPS = 6

        /** Download-merge-upload passes before giving up on a file other devices keep rewriting. */
        const val MAX_PASSES = 4
    }
}

/** Rows written here by a merge (log line only). */
private fun LocalChanges.count(): Int = profiles.size + settings.size + progress.size + favorites.size + dismissals.size

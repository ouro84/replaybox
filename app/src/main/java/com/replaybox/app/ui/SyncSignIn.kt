package com.replaybox.app.ui

import android.content.Intent
import android.content.IntentSender
import com.replaybox.R
import com.replaybox.core.google.GoogleResult
import com.replaybox.core.google.SignInStep
import com.replaybox.core.google.monotonicMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * « Se connecter avec Google », held by the app, not the page: Play services' account picker
 * answers [MainActivity], whose launcher is registered again when the activity is recreated (a
 * low-RAM box may drop it while the picker is open). The answer lands here even if the page was
 * left, and the page shows [notice] when it comes back. [scope] is the app's IO scope.
 */
internal class SyncSignInFlow(
    private val scope: CoroutineScope,
    private val signIn: suspend () -> GoogleResult<SignInStep>,
    private val completeSignIn: suspend (Intent?) -> GoogleResult<*>,
    /** A sign-in went through: sync now. Needed when the account was already signed in (« Se reconnecter »). */
    private val onSignedIn: () -> Unit = {},
    /** Monotonic milliseconds: how long [busy] has been on, for [signingIn]. */
    private val now: () -> Long = ::monotonicMillis,
) {
    private val mutableBusy = MutableStateFlow(false)

    /** A sign-in runs: from the button until Play services answered. */
    val busy: StateFlow<Boolean> = mutableBusy.asStateFlow()

    @Volatile
    private var busySince = 0L

    /**
     * [busy] for less than [SIGNING_IN_MAX_MS]: the Synchro skips its return-to-foreground Sync
     * meanwhile (the sign-in asks for its own). Bounded: a picker answer that never comes back must
     * not stop that Sync for good.
     */
    val signingIn: Boolean get() = busy.value && now() - busySince < SIGNING_IN_MAX_MS

    private val mutableNotice = MutableStateFlow<SyncNotice?>(null)

    /** What the last sign-in said when it did not go through. */
    val notice: StateFlow<SyncNotice?> = mutableNotice.asStateFlow()

    /**
     * Asks Play services for the account; [launch] opens its picker (called on the caller's
     * thread, the main one) and answers whether it could. Then [complete] ends the sign-in.
     */
    suspend fun begin(launch: (IntentSender) -> Boolean) {
        if (!mutableBusy.compareAndSet(expect = false, update = true)) return
        busySince = now()
        mutableNotice.value = null
        var pickerOpen = false
        try {
            when (val step = scope.async { signIn() }.await()) {
                is GoogleResult.Err -> finish(SyncUi.signInNotice(step))
                is GoogleResult.Ok -> when (val next = step.value) {
                    is SignInStep.NeedsConsent ->
                        if (launch(next.intentSender)) {
                            pickerOpen = true
                        } else {
                            finish(SyncNotice(R.string.sync_signin_failed, error = true))
                        }
                    else -> done()
                }
            }
        } catch (e: CancellationException) {
            finish(null)
            throw e
        } finally {
            // Anything else that ends here (an exception through the await) frees the button too.
            if (!pickerOpen && mutableBusy.value) finish(SyncNotice(R.string.sync_signin_failed, error = true))
        }
    }

    /** The picker's answer, from [MainActivity]; also after the activity or the process was recreated. */
    fun complete(data: Intent?) {
        busySince = now()
        mutableBusy.value = true
        scope.launch {
            val result = completeSignIn(data)
            if (result is GoogleResult.Ok) done() else finish(SyncUi.signInNotice(result))
        }
    }

    fun clearNotice() {
        mutableNotice.value = null
    }

    private fun done() {
        finish(null)
        onSignedIn()
    }

    private fun finish(notice: SyncNotice?) {
        mutableNotice.value = notice
        mutableBusy.value = false
    }

    companion object {
        /** Longer than any picker visit: past it, [signingIn] lets the foreground Sync run again. */
        const val SIGNING_IN_MAX_MS = 2 * 60_000L
    }
}

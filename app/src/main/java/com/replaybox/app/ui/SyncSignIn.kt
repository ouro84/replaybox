package com.replaybox.app.ui

import android.content.Intent
import android.content.IntentSender
import com.replaybox.R
import com.replaybox.core.google.GoogleResult
import com.replaybox.core.google.SignInStep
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
) {
    private val mutableBusy = MutableStateFlow(false)

    /** A sign-in runs: from the button until Play services answered. */
    val busy: StateFlow<Boolean> = mutableBusy.asStateFlow()

    private val mutableNotice = MutableStateFlow<SyncNotice?>(null)

    /** What the last sign-in said when it did not go through. */
    val notice: StateFlow<SyncNotice?> = mutableNotice.asStateFlow()

    /**
     * Asks Play services for the account; [launch] opens its picker (called on the caller's
     * thread, the main one) and answers whether it could. Then [complete] ends the sign-in.
     */
    suspend fun begin(launch: (IntentSender) -> Boolean) {
        if (!mutableBusy.compareAndSet(expect = false, update = true)) return
        mutableNotice.value = null
        try {
            when (val step = scope.async { signIn() }.await()) {
                is GoogleResult.Err -> finish(SyncUi.signInNotice(step))
                is GoogleResult.Ok -> when (val next = step.value) {
                    is SignInStep.NeedsConsent ->
                        if (!launch(next.intentSender)) finish(SyncNotice(R.string.sync_signin_failed, error = true))
                    else -> done()
                }
            }
        } catch (e: CancellationException) {
            finish(null)
            throw e
        }
    }

    /** The picker's answer, from [MainActivity]; also after the activity or the process was recreated. */
    fun complete(data: Intent?) {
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
}

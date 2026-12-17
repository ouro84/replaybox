package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.R
import com.replaybox.core.google.GoogleFailure
import com.replaybox.core.google.GoogleResult
import com.replaybox.core.google.SignInStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The sign-in outlives the Synchronisation page: its answer and its message wait for the page. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncSignInFlowTest {

    @Test
    fun `a refused sign-in leaves a message and frees the button`() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val flow = SyncSignInFlow(scope, { GoogleResult.Err(GoogleFailure.OFFLINE, "x") }, { GoogleResult.Ok(Unit) })

        flow.begin { error("no picker without consent") }

        assertThat(flow.notice.value).isEqualTo(SyncNotice(R.string.sync_signin_offline, error = true))
        assertThat(flow.busy.value).isFalse()
        scope.cancel()
    }

    @Test
    fun `an account already granted signs in without the picker`() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        var synced = 0
        val flow = SyncSignInFlow(scope, { GoogleResult.Ok(SignInStep.Done) }, { GoogleResult.Ok(Unit) }, onSignedIn = { synced++ })

        flow.begin { error("no picker") }

        // Signed in again over a signed-in account (« Se reconnecter »): the Sync runs at once.
        assertThat(synced).isEqualTo(1)
        assertThat(flow.notice.value).isNull()
        assertThat(flow.busy.value).isFalse()
        scope.cancel()
    }

    @Test
    fun `the picker's answer lands even with no page waiting for it`() = runTest {
        // The activity (or the process) was recreated while the picker was open: no begin() here.
        val scope = CoroutineScope(coroutineContext + Job())
        val flow = SyncSignInFlow(scope, { error("not asked") }, { GoogleResult.Err(GoogleFailure.DENIED, "cancelled") })

        flow.complete(null)
        runCurrent()

        assertThat(flow.notice.value).isEqualTo(SyncUi.signInNotice(GoogleResult.Err(GoogleFailure.DENIED, "x")))
        assertThat(flow.busy.value).isFalse()

        flow.clearNotice()
        assertThat(flow.notice.value).isNull()
        scope.cancel()
    }
}

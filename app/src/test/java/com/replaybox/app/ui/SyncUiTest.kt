package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.R
import com.replaybox.core.google.GoogleAccountState
import com.replaybox.core.google.GoogleFailure
import com.replaybox.core.google.GoogleResult
import com.replaybox.core.sync.SyncProblem
import com.replaybox.core.sync.SyncState
import org.junit.Test

class SyncUiTest {

    private val signedIn = SyncState(account = GoogleAccountState.SignedIn("a@example.invalid"))
    private val now = 1_800_000_000_000L

    @Test
    fun pageFollowsTheAccountAndPlayServices() {
        assertThat(SyncUi.page(SyncState(), available = true)).isEqualTo(SyncPage.LOADING)
        assertThat(SyncUi.page(SyncState(account = GoogleAccountState.SignedOut), available = null)).isEqualTo(SyncPage.LOADING)
        assertThat(SyncUi.page(SyncState(account = GoogleAccountState.SignedOut), available = false)).isEqualTo(SyncPage.UNAVAILABLE)
        assertThat(SyncUi.page(SyncState(account = GoogleAccountState.SignedOut), available = true)).isEqualTo(SyncPage.SIGNED_OUT)
        assertThat(SyncUi.page(SyncState(account = GoogleAccountState.NeedsSignIn(null)), available = true)).isEqualTo(SyncPage.NEEDS_SIGN_IN)
        // Signed in, the page stays even if Play services went away (sign-out still works).
        assertThat(SyncUi.page(signedIn, available = false)).isEqualTo(SyncPage.SIGNED_IN)
        // Drive refused the grant of a signed-in account: « Se reconnecter », not a dead end.
        assertThat(SyncUi.page(signedIn.copy(problem = SyncProblem.NEEDS_SIGN_IN), available = true)).isEqualTo(SyncPage.NEEDS_SIGN_IN)
    }

    @Test
    fun whenLineReadsInWords() {
        assertThat(SyncUi.whenLine(signedIn, now)).isEqualTo(SyncWhen.Never)
        assertThat(SyncUi.whenLine(signedIn.copy(running = true), now)).isEqualTo(SyncWhen.Running(first = true))
        assertThat(SyncUi.whenLine(signedIn.copy(running = true, lastSyncAt = now), now)).isEqualTo(SyncWhen.Running(first = false))
        assertThat(SyncUi.whenLine(signedIn.copy(paused = true, lastSyncAt = now), now)).isEqualTo(SyncWhen.Paused)
        assertThat(SyncUi.whenLine(signedIn.copy(lastSyncAt = now - 59_000), now)).isEqualTo(SyncWhen.JustNow)
        assertThat(SyncUi.whenLine(signedIn.copy(lastSyncAt = now - 5 * 60_000), now)).isEqualTo(SyncWhen.MinutesAgo(5))
        assertThat(SyncUi.whenLine(signedIn.copy(lastSyncAt = now - 3 * 3_600_000 - 1), now)).isEqualTo(SyncWhen.HoursAgo(3))
        assertThat(SyncUi.whenLine(signedIn.copy(lastSyncAt = now - 25 * 3_600_000L), now))
            .isEqualTo(SyncWhen.OnDate(now - 25 * 3_600_000L))
    }

    @Test
    fun onlyProblemsTheUserMustActOnAlertTheRow() {
        assertThat(SyncUi.needsAttention(null)).isFalse()
        assertThat(SyncUi.needsAttention(SyncProblem.OFFLINE)).isFalse()
        assertThat(SyncUi.needsAttention(SyncProblem.RETRY_LATER)).isFalse()
        for (problem in SyncProblem.values().filter { it != SyncProblem.OFFLINE && it != SyncProblem.RETRY_LATER }) {
            assertThat(SyncUi.needsAttention(problem)).isTrue()
        }
    }

    @Test
    fun everyProblemHasItsOwnLine() {
        val texts = SyncProblem.values().map(SyncUi::problemText)
        assertThat(texts.toSet()).hasSize(texts.size)
        assertThat(SyncUi.problemText(SyncProblem.REMOTE_TOO_NEW)).isEqualTo(R.string.sync_problem_too_new)
    }

    @Test
    fun signInAndClearFailuresAreWorded() {
        assertThat(SyncUi.signInNotice(GoogleResult.Ok(Unit))).isNull()
        assertThat(SyncUi.signInNotice(GoogleResult.Err(GoogleFailure.DENIED, "x")))
            .isEqualTo(SyncNotice(R.string.sync_signin_cancelled, error = false))
        assertThat(SyncUi.signInNotice(GoogleResult.Err(GoogleFailure.OFFLINE, "x"))!!.text).isEqualTo(R.string.sync_signin_offline)
        assertThat(SyncUi.signInNotice(GoogleResult.Err(GoogleFailure.SERVICE, "x"))!!.text).isEqualTo(R.string.sync_signin_failed)
        // A build Google doesn't know (signing SHA-1 without a client): said apart, it's not the account.
        assertThat(SyncUi.signInNotice(GoogleResult.Err(GoogleFailure.SETUP, "x")))
            .isEqualTo(SyncNotice(R.string.sync_setup, error = true))
        assertThat(SyncUi.problemText(SyncProblem.SETUP)).isEqualTo(R.string.sync_setup)
        assertThat(SyncUi.clearNotice(GoogleResult.Ok(1))).isNull()
        assertThat(SyncUi.clearNotice(GoogleResult.Err(GoogleFailure.OFFLINE, "x"))!!.text).isEqualTo(R.string.sync_clear_failed_offline)
        assertThat(SyncUi.clearNotice(GoogleResult.Err(GoogleFailure.RETRY_LATER, "x"))!!.text).isEqualTo(R.string.sync_clear_failed)
    }

    @Test
    fun homeShowsOnlyProblemsTheUserMustFix() {
        assertThat(SyncUi.homeAlert(SyncState())).isNull()
        assertThat(SyncUi.homeAlert(SyncState(account = GoogleAccountState.SignedOut))).isNull()
        assertThat(SyncUi.homeAlert(signedIn)).isNull()
        assertThat(SyncUi.homeAlert(signedIn.copy(problem = SyncProblem.OFFLINE))).isNull()
        assertThat(SyncUi.homeAlert(signedIn.copy(problem = SyncProblem.RETRY_LATER))).isNull()
        // The pause after « Effacer » is a choice, not a problem.
        assertThat(SyncUi.homeAlert(signedIn.copy(paused = true))).isNull()
        assertThat(SyncUi.homeAlert(signedIn.copy(problem = SyncProblem.DRIVE_FULL))).isEqualTo(SyncProblem.DRIVE_FULL)
        assertThat(SyncUi.homeAlert(signedIn.copy(problem = SyncProblem.DRIVE_FULL, running = true))).isNull()
        assertThat(SyncUi.homeAlert(SyncState(account = GoogleAccountState.NeedsSignIn(null)))).isEqualTo(SyncProblem.NEEDS_SIGN_IN)
    }

    @Test
    fun everyHomeAlertHasItsOwnText() {
        val shown = SyncProblem.values().filter(SyncUi::needsAttention)
        val texts = shown.map { SyncUi.homeText(it) }
        assertThat(texts).doesNotContain(null)
        assertThat(texts.toSet()).hasSize(shown.size)
        assertThat(SyncUi.homeText(SyncProblem.OFFLINE)).isNull()
        assertThat(SyncUi.homeText(SyncProblem.SETUP)).isEqualTo(R.string.sync_home_setup)
    }
}

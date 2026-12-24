package com.replaybox.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.google.GoogleAccountState
import com.replaybox.core.google.GoogleFailure
import com.replaybox.core.google.GoogleResult
import com.replaybox.core.sync.SyncProblem
import com.replaybox.core.sync.SyncState
import com.replaybox.core.sync.SyncTrigger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Which Paramètres > Synchronisation page shows. */
internal enum class SyncPage { LOADING, UNAVAILABLE, SIGNED_OUT, SIGNED_IN, NEEDS_SIGN_IN }

/** The « when » line of a signed-in page. */
internal sealed interface SyncWhen {
    data class Running(val first: Boolean) : SyncWhen
    object Paused : SyncWhen
    object Never : SyncWhen
    object JustNow : SyncWhen
    data class MinutesAgo(val minutes: Int) : SyncWhen
    data class HoursAgo(val hours: Int) : SyncWhen
    data class OnDate(val at: Long) : SyncWhen
}

/** A one-line answer to an action of the page (sign-in, sign-out, clear); [error] in Soft Coral. */
internal data class SyncNotice(@StringRes val text: Int, val error: Boolean)

/** The Paramètres row summary; [alert] in Soft Coral. Null [text] while the account is read. */
internal data class SyncSummary(val text: String?, val alert: Boolean)

/** Pure rules of the Synchronisation row and page (tested in SyncUiTest). */
internal object SyncUi {

    /**
     * [available] null while Play services is asked. A signed-in device keeps its page even if Play
     * services went away. Drive refusing the grant of a signed-in account (a 403 without a token
     * refresh, DENIED) asks for a new sign-in too: the page offers « Se reconnecter ».
     */
    fun page(state: SyncState, available: Boolean?): SyncPage = when (state.account) {
        null -> SyncPage.LOADING
        is GoogleAccountState.SignedIn ->
            if (state.problem == SyncProblem.NEEDS_SIGN_IN && !state.running) SyncPage.NEEDS_SIGN_IN else SyncPage.SIGNED_IN
        is GoogleAccountState.NeedsSignIn -> SyncPage.NEEDS_SIGN_IN
        GoogleAccountState.SignedOut -> when (available) {
            null -> SyncPage.LOADING
            false -> SyncPage.UNAVAILABLE
            true -> SyncPage.SIGNED_OUT
        }
    }

    fun whenLine(state: SyncState, now: Long): SyncWhen {
        val last = state.lastSyncAt
        return when {
            state.running -> SyncWhen.Running(first = last == null)
            state.paused -> SyncWhen.Paused
            last == null -> SyncWhen.Never
            now - last < MINUTE_MS -> SyncWhen.JustNow
            now - last < HOUR_MS -> SyncWhen.MinutesAgo(((now - last) / MINUTE_MS).toInt())
            now - last < DAY_MS -> SyncWhen.HoursAgo(((now - last) / HOUR_MS).toInt())
            else -> SyncWhen.OnDate(last)
        }
    }

    @StringRes
    fun problemText(problem: SyncProblem): Int = when (problem) {
        SyncProblem.OFFLINE -> R.string.sync_problem_offline
        SyncProblem.RETRY_LATER -> R.string.sync_problem_retry
        SyncProblem.DRIVE_FULL -> R.string.sync_problem_drive_full
        SyncProblem.NEEDS_SIGN_IN -> R.string.sync_needs_sign_in
        SyncProblem.PLAY_SERVICES_UNAVAILABLE -> R.string.sync_problem_play_services
        SyncProblem.SETUP -> R.string.sync_setup
        SyncProblem.REMOTE_TOO_NEW -> R.string.sync_problem_too_new
        SyncProblem.REMOTE_UNREADABLE -> R.string.sync_problem_unreadable
        SyncProblem.CLOCK_SUSPECT -> R.string.sync_problem_clock
    }

    /** Offline and « Google busy » retry by themselves: not an alert on the Paramètres row. */
    fun needsAttention(problem: SyncProblem?): Boolean =
        problem != null && problem != SyncProblem.OFFLINE && problem != SyncProblem.RETRY_LATER

    /**
     * The Home sync notice (DESIGN.md « Sync notice »): a problem only the user fixes, while signed
     * in or asked to sign in again; null otherwise (offline and « Google busy » heal alone).
     */
    fun homeAlert(state: SyncState): SyncProblem? = when (state.account) {
        is GoogleAccountState.NeedsSignIn -> SyncProblem.NEEDS_SIGN_IN
        is GoogleAccountState.SignedIn -> state.problem?.takeIf { needsAttention(it) && !state.running }
        else -> null
    }

    /** The Home notice's two lines for [problem]; null for the problems that never show there. */
    @StringRes
    fun homeText(problem: SyncProblem): Int? = when (problem) {
        SyncProblem.OFFLINE, SyncProblem.RETRY_LATER -> null
        SyncProblem.NEEDS_SIGN_IN -> R.string.sync_home_sign_in
        SyncProblem.DRIVE_FULL -> R.string.sync_home_drive_full
        SyncProblem.PLAY_SERVICES_UNAVAILABLE -> R.string.sync_home_play_services
        SyncProblem.SETUP -> R.string.sync_home_setup
        SyncProblem.REMOTE_TOO_NEW -> R.string.sync_home_too_new
        SyncProblem.REMOTE_UNREADABLE -> R.string.sync_home_unreadable
        SyncProblem.CLOCK_SUSPECT -> R.string.sync_home_clock
    }

    /** What a failed sign-in step says; null when it went through. */
    fun signInNotice(result: GoogleResult<*>): SyncNotice? = when (result) {
        is GoogleResult.Ok -> null
        is GoogleResult.Err -> when (result.failure) {
            GoogleFailure.DENIED -> SyncNotice(R.string.sync_signin_cancelled, error = false)
            GoogleFailure.OFFLINE -> SyncNotice(R.string.sync_signin_offline, error = true)
            GoogleFailure.PLAY_SERVICES_UNAVAILABLE -> SyncNotice(R.string.sync_unavailable, error = true)
            GoogleFailure.SETUP -> SyncNotice(R.string.sync_setup, error = true)
            else -> SyncNotice(R.string.sync_signin_failed, error = true)
        }
    }

    /** What a failed « Effacer » says; null when it went through. */
    fun clearNotice(result: GoogleResult<*>): SyncNotice? = when (result) {
        is GoogleResult.Ok -> null
        is GoogleResult.Err -> when (result.failure) {
            GoogleFailure.OFFLINE -> SyncNotice(R.string.sync_clear_failed_offline, error = true)
            GoogleFailure.NEEDS_SIGN_IN -> SyncNotice(R.string.sync_needs_sign_in, error = true)
            else -> SyncNotice(R.string.sync_clear_failed, error = true)
        }
    }

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS
}

/** Whether Play services can run the account picker here; null while it is asked (off the main thread). */
@Composable
internal fun rememberSyncAvailable(): Boolean? {
    var available by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        available = withContext(Dispatchers.IO) { ReplayboxApplication.googleAccount.syncAvailable }
    }
    return available
}

/** « Désactivée », the e-mail (« Activée » without one), « Reconnexion nécessaire »… */
@Composable
internal fun syncSummary(state: SyncState, available: Boolean?): SyncSummary {
    val account = state.account
    return when {
        account is GoogleAccountState.SignedIn -> {
            val name = account.email ?: stringResource(R.string.sync_summary_on)
            when {
                SyncUi.needsAttention(state.problem) -> SyncSummary(stringResource(R.string.sync_summary_problem, name), alert = true)
                state.paused -> SyncSummary(stringResource(R.string.sync_summary_paused, name), alert = false)
                else -> SyncSummary(name, alert = false)
            }
        }
        account is GoogleAccountState.NeedsSignIn -> SyncSummary(stringResource(R.string.sync_summary_reconnect), alert = true)
        account == null || available == null -> SyncSummary(null, alert = false)
        !available -> SyncSummary(stringResource(R.string.sync_summary_unavailable), alert = false)
        else -> SyncSummary(stringResource(R.string.sync_summary_off), alert = false)
    }
}

/**
 * Paramètres > Synchronisation (SPEC « Synchro : déclencheurs et écran »). Signed out: what the
 * Synchro does and « Se connecter avec Google » (the Play services account picker, box included).
 * Signed in: the account, when it last synced or what went wrong, « Synchroniser maintenant »,
 * « Se déconnecter » (local data kept) and « Effacer les données synchronisées » (confirmed first).
 * Initial focus: the page's first button; Back: Paramètres, on « Synchronisation ».
 */
@Composable
fun SyncScreen() {
    val orchestrator = ReplayboxApplication.syncOrchestrator
    val state by orchestrator.state.collectAsState()
    val available = rememberSyncAvailable()
    val page = SyncUi.page(state, available)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<SyncNotice?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var refocusClear by remember { mutableStateOf(false) }
    val primary = remember { FocusRequester() }
    val signOut = remember { FocusRequester() }
    val clear = remember { FocusRequester() }
    // The « il y a … » line moves on while the page is open.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }

    // The account picker and the consent screen: Play services' activity, answered to MainActivity
    // (SyncSignInFlow), so a page left or an activity recreated meanwhile loses nothing.
    val signInFlow = ReplayboxApplication.syncSignIn
    val signingIn by signInFlow.busy.collectAsState()
    val signInNotice by signInFlow.notice.collectAsState()
    val activity = LocalContext.current as? MainActivity
    DisposableEffect(Unit) {
        // Shown once back on the page; not days later.
        onDispose { if (!signInFlow.busy.value) signInFlow.clearNotice() }
    }

    fun signIn() {
        if (busy || signingIn) return
        notice = null
        scope.launch { signInFlow.begin { sender -> activity?.launchSyncPicker(sender) ?: false } }
    }

    fun signOutNow() {
        if (busy || signingIn) return
        busy = true
        notice = null
        signInFlow.clearNotice()
        scope.launch {
            val result = withContext(Dispatchers.IO) { ReplayboxApplication.googleAccount.signOut() }
            if (result is GoogleResult.Err) notice = SyncNotice(R.string.sync_signout_not_revoked, error = false)
            busy = false
        }
    }

    fun clearNow() {
        if (busy || signingIn) return
        busy = true
        notice = null
        signInFlow.clearNotice()
        scope.launch {
            notice = SyncUi.clearNotice(withContext(Dispatchers.IO) { orchestrator.clearRemote() })
            busy = false
        }
    }

    // A new page (signed in after the picker, signed out…) puts the focus on its first button.
    LaunchedEffect(page) {
        if (page != SyncPage.LOADING && page != SyncPage.UNAVAILABLE) runCatching { primary.requestFocus() }
    }
    LaunchedEffect(refocusClear) {
        if (refocusClear) {
            runCatching { clear.requestFocus() }
            refocusClear = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = Rb.contentStart, top = Rb.safeTop + 8.dp, end = Rb.safeHorizontal, bottom = Rb.safeBottom),
    ) {
        ScreenTitle(stringResource(R.string.settings_sync))
        Spacer(Modifier.size(12.dp))
        Column(Modifier.widthIn(max = SYNC_TEXT_WIDTH), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (page) {
                SyncPage.LOADING -> Unit
                SyncPage.UNAVAILABLE -> Text(stringResource(R.string.sync_unavailable), style = RbType.body, color = Rb.textSecondary)
                SyncPage.SIGNED_OUT -> {
                    Text(stringResource(R.string.sync_intro), style = RbType.body, color = Rb.text)
                    Text(stringResource(R.string.sync_first_merge), style = RbType.body, color = Rb.textSecondary)
                    Text(stringResource(R.string.sync_privacy), style = RbType.meta, color = Rb.textSecondary)
                }
                SyncPage.SIGNED_IN -> {
                    AccountLine(state.account)
                    state.problem?.takeIf { !state.running }?.let {
                        Text(stringResource(SyncUi.problemText(it)), style = RbType.body, color = Rb.error)
                    }
                    Text(whenText(SyncUi.whenLine(state, now)), style = RbType.body, color = Rb.textSecondary)
                }
                SyncPage.NEEDS_SIGN_IN -> {
                    AccountLine(state.account)
                    Text(stringResource(R.string.sync_needs_sign_in), style = RbType.body, color = Rb.error)
                }
            }
            (notice ?: signInNotice)?.let {
                Text(stringResource(it.text), style = RbType.body, color = if (it.error) Rb.error else Rb.textSecondary)
            }
            if (busy || signingIn) Text(stringResource(R.string.loading), style = RbType.body, color = Rb.textSecondary)
        }
        if (page == SyncPage.SIGNED_OUT || page == SyncPage.SIGNED_IN || page == SyncPage.NEEDS_SIGN_IN) {
            ButtonRow(Modifier.padding(top = 24.dp)) { cell ->
                when (page) {
                    SyncPage.SIGNED_OUT -> PanelButton(stringResource(R.string.sync_sign_in), icon = null, requester = primary, modifier = cell, onClick = ::signIn)
                    SyncPage.SIGNED_IN -> {
                        PanelButton(
                            stringResource(R.string.sync_now),
                            icon = null,
                            requester = primary,
                            modifier = cell,
                            onClick = {
                                // Not during a clear: the clear pauses this device when it ends.
                                if (!busy) {
                                    notice = null
                                    orchestrator.request(SyncTrigger.MANUAL)
                                }
                            },
                        )
                        PanelButton(stringResource(R.string.sync_sign_out), icon = null, requester = signOut, modifier = cell, onClick = ::signOutNow)
                    }
                    else -> {
                        PanelButton(stringResource(R.string.sync_reconnect), icon = null, requester = primary, modifier = cell, onClick = ::signIn)
                        PanelButton(stringResource(R.string.sync_sign_out), icon = null, requester = signOut, modifier = cell, onClick = ::signOutNow)
                    }
                }
            }
        }
        if (page == SyncPage.SIGNED_IN) {
            Spacer(Modifier.size(32.dp))
            Text(
                stringResource(R.string.sync_clear_hint),
                style = RbType.meta,
                color = Rb.textSecondary,
                modifier = Modifier.widthIn(max = SYNC_TEXT_WIDTH),
            )
            ButtonRow(Modifier.padding(top = 12.dp)) { cell ->
                PanelButton(stringResource(R.string.sync_clear), icon = null, requester = clear, modifier = cell, onClick = { if (!busy) confirmClear = true })
            }
        }
    }

    if (confirmClear) {
        val close = {
            confirmClear = false
            refocusClear = true
        }
        ActionDialog(
            title = stringResource(R.string.sync_clear_title),
            hint = stringResource(R.string.sync_clear_dialog_hint),
            actions = listOf(
                DialogAction(stringResource(R.string.sync_clear_confirm)) {
                    close()
                    clearNow()
                },
            ),
            onDismiss = close,
        )
    }
}

@Composable
private fun AccountLine(account: GoogleAccountState?) {
    val email = when (account) {
        is GoogleAccountState.SignedIn -> account.email
        is GoogleAccountState.NeedsSignIn -> account.email
        else -> null
    }
    Text(
        text = if (email != null) stringResource(R.string.sync_account, email) else stringResource(R.string.sync_account_unknown),
        style = RbType.bodyStrong,
        color = Rb.text,
    )
}

@Composable
private fun whenText(line: SyncWhen): String = when (line) {
    is SyncWhen.Running -> stringResource(if (line.first) R.string.sync_running_first else R.string.sync_running)
    SyncWhen.Paused -> stringResource(R.string.sync_paused)
    SyncWhen.Never -> stringResource(R.string.sync_never)
    SyncWhen.JustNow -> stringResource(R.string.sync_just_now)
    is SyncWhen.MinutesAgo -> pluralStringResource(R.plurals.sync_minutes_ago, line.minutes, line.minutes)
    is SyncWhen.HoursAgo -> pluralStringResource(R.plurals.sync_hours_ago, line.hours, line.hours)
    is SyncWhen.OnDate -> {
        val date = Date(line.at)
        stringResource(
            R.string.sync_on_date,
            SimpleDateFormat("dd/MM", Locale.FRANCE).format(date),
            SimpleDateFormat("HH:mm", Locale.FRANCE).format(date),
        )
    }
}

/** Body text column, as on a Provider page: about 75 characters at 18 sp. */
private val SYNC_TEXT_WIDTH = 720.dp

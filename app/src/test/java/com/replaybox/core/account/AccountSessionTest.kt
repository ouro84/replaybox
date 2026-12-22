package com.replaybox.core.account

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import java.io.IOException

/** When a Provider account signs in, and above all when it does not. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountSessionTest {

    private val old = "old@example.test" to "pw-old"
    private val new = "new@example.test" to "pw-new"
    private val store = MemoryCredentials(old)

    /** The e-mails signed in with, in order. */
    private val logins = mutableListOf<String>()
    private val errors = HashMap<String, Exception>()
    private val gates = HashMap<String, CompletableDeferred<Unit>>()
    private var lifetime = HOUR

    private fun accounts(body: suspend TestScope.(AccountSession<String>) -> Unit) = runTest {
        val background = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        try {
            body(
                AccountSession(store, background, { currentTime }) { email, _ ->
                    logins += email
                    val session = "$email #${logins.size}"
                    // As OkHttp's execute(): cancelling does not end the call.
                    withContext(NonCancellable) { gates[email]?.await() }
                    errors[email]?.let { throw it }
                    AccountSession.Fresh(session, lifetime)
                },
            )
        } finally {
            background.cancel()
        }
    }

    private fun refusal(failure: AccountFailure) = AccountException(failure, "refused")

    private suspend fun AccountSession<String>.error() = runCatching { get() }.exceptionOrNull()

    @Test
    fun `a refused password is sent once, until the viewer signs in`() = accounts { session ->
        val refused = refusal(AccountFailure.INVALID_CREDENTIALS)
        errors[old.first] = refused

        repeat(6) {
            assertThat(session.error()).isSameInstanceAs(refused)
            advanceTimeBy(HOUR)
        }
        assertThat(logins).hasSize(1)

        // Paramètres always asks, even for the same pair, and what it is told is remembered too.
        assertThat(runCatching { session.signIn(old.first, old.second) }.exceptionOrNull()).isSameInstanceAs(refused)
        assertThat(logins).hasSize(2)
        session.error()
        assertThat(logins).hasSize(2)

        errors.clear()
        session.signIn(old.first, old.second)
        assertThat(session.get()).isEqualTo("old@example.test #3")
    }

    @Test
    fun `a refused renewal is remembered as well, while the kept session lasts`() = accounts { session ->
        val kept = session.get()
        advanceTimeBy(2 * MINUTE)
        errors[old.first] = refusal(AccountFailure.INVALID_CREDENTIALS)

        repeat(3) { assertThat(runCatching { session.get(refused = kept) }.isFailure).isTrue() }

        assertThat(logins).hasSize(2)
        assertThat(session.get()).isEqualTo(kept)
    }

    @Test
    fun `new credentials written by the handoff are tried`() = accounts { session ->
        errors[old.first] = refusal(AccountFailure.INVALID_CREDENTIALS)
        session.error()

        store.saveNow(new.first, new.second)

        assertThat(session.get()).isEqualTo("new@example.test #2")
    }

    @Test
    fun `a locked account is left alone for 15 minutes`() = accounts { session ->
        errors[old.first] = refusal(AccountFailure.ACCOUNT_LOCKED)
        session.error()
        advanceTimeBy(15 * MINUTE - 1)
        assertThat((session.error() as AccountException).failure).isEqualTo(AccountFailure.ACCOUNT_LOCKED)
        assertThat(logins).hasSize(1)

        advanceTimeBy(1)
        errors.clear()
        assertThat(session.get()).isEqualTo("old@example.test #2")
    }

    @Test
    fun `an outage is not remembered`() = accounts { session ->
        for (outage in listOf(refusal(AccountFailure.SERVICE), IOException("offline"))) {
            errors[old.first] = outage
            assertThat(session.error()).isSameInstanceAs(outage)
        }
        assertThat(logins).hasSize(2)
        errors.clear()
        assertThat(session.get()).isNotNull()
    }

    @Test
    fun `a refusal for an unknown reason is left alone for 5 minutes`() = accounts { session ->
        val rejected = refusal(AccountFailure.REJECTED)
        errors[old.first] = rejected
        session.error()
        advanceTimeBy(5 * MINUTE - 1)
        // The same error: Santé tells by it that nothing was asked again.
        assertThat(session.error()).isSameInstanceAs(rejected)
        assertThat(logins).hasSize(1)

        advanceTimeBy(1)
        session.error()
        assertThat(logins).hasSize(2)

        // The viewer does not have to wait.
        errors.clear()
        session.signIn(old.first, old.second)
        assertThat(session.get()).isEqualTo("old@example.test #3")
    }

    @Test
    fun `callers share one sign-in, which goes on when they leave`() = accounts { session ->
        val gate = CompletableDeferred<Unit>().also { gates[old.first] = it }
        val zapped = launch { session.get() }
        runCurrent()
        zapped.cancel()
        runCurrent()
        assertThat(zapped.isCompleted).isTrue()

        val callers = List(2) { async { session.get() } }
        runCurrent()
        gate.complete(Unit)

        assertThat(callers.map { it.await() }.distinct()).containsExactly("old@example.test #1")
        assertThat(session.get()).isEqualTo("old@example.test #1")
        assertThat(logins).hasSize(1)
    }

    @Test
    fun `callers share one refusal`() = accounts { session ->
        errors[old.first] = refusal(AccountFailure.INVALID_CREDENTIALS)
        val gate = CompletableDeferred<Unit>().also { gates[old.first] = it }
        val callers = List(2) { async { session.error() } }
        runCurrent()
        gate.complete(Unit)

        callers.forEach { assertThat(it.await()).isInstanceOf(AccountException::class.java) }
        assertThat(logins).hasSize(1)
    }

    @Test
    fun `a sign-out during a sign-in drops its result`() = accounts { session ->
        val gate = CompletableDeferred<Unit>().also { gates[old.first] = it }
        val caller = async { session.get() }
        runCurrent()

        session.signOut()
        gate.complete(Unit)

        assertThat(caller.await()).isNull()
        assertThat(store.pair).isNull()
        assertThat(session.get()).isNull()
        assertThat(logins).hasSize(1)
    }

    @Test
    fun `a renewal of the account before never replaces the new one`() = accounts { session ->
        val gate = CompletableDeferred<Unit>().also { gates[old.first] = it }
        val caller = async { session.get() }
        runCurrent()

        session.signIn(new.first, new.second)
        gate.complete(Unit)

        assertThat(caller.await()).isEqualTo("new@example.test #2")
        assertThat(session.get()).isEqualTo("new@example.test #2")
        assertThat(store.pair).isEqualTo(new)
        assertThat(logins).containsExactly(old.first, new.first).inOrder()
    }

    @Test
    fun `a refused password of the account before says nothing of the new one`() = accounts { session ->
        errors[old.first] = refusal(AccountFailure.INVALID_CREDENTIALS)
        val gate = CompletableDeferred<Unit>().also { gates[old.first] = it }
        val caller = async { session.get() }
        runCurrent()

        session.signIn(new.first, new.second)
        gate.complete(Unit)

        assertThat(caller.await()).isEqualTo("new@example.test #2")
        assertThat(session.get()).isEqualTo("new@example.test #2")
    }

    @Test
    fun `a refused session is renewed once for everyone who held it`() = accounts { session ->
        val kept = session.get()
        advanceTimeBy(MINUTE)

        val renewed = session.get(refused = kept)
        assertThat(renewed).isEqualTo("old@example.test #2")
        // Another Chaîne, with the same old token.
        assertThat(session.get(refused = kept)).isEqualTo(renewed)
        // Refused as well, but just made: another one would not help.
        assertThat(session.get(refused = renewed)).isEqualTo(renewed)
        assertThat(logins).hasSize(2)

        advanceTimeBy(MINUTE)
        assertThat(session.get(refused = renewed)).isEqualTo("old@example.test #3")
    }

    @Test
    fun `a failed sign-in leaves the account and its session as they were`() = accounts { session ->
        val kept = session.get()
        errors[new.first] = refusal(AccountFailure.INVALID_CREDENTIALS)

        assertThat(runCatching { session.signIn(new.first, "typo") }.isFailure).isTrue()

        assertThat(store.pair).isEqualTo(old)
        assertThat(session.get()).isEqualTo(kept)
        assertThat(logins).hasSize(2)
    }

    @Test
    fun `a sign-in whose page is left stores nothing`() = accounts { session ->
        val gate = CompletableDeferred<Unit>().also { gates[new.first] = it }
        val left = launch { session.signIn(new.first, new.second) }
        runCurrent()
        left.cancel()
        gate.complete(Unit)
        left.join()

        assertThat(store.pair).isEqualTo(old)
        assertThat(session.get()).isEqualTo("old@example.test #2")
    }

    @Test
    fun `a sign-out during a sign-in asked by the viewer stores nothing`() = accounts { session ->
        val gate = CompletableDeferred<Unit>().also { gates[new.first] = it }
        val replaced = async { runCatching { session.signIn(new.first, new.second) } }
        runCurrent()
        session.signOut()
        gate.complete(Unit)

        assertThat(replaced.await().isFailure).isTrue()
        assertThat(store.pair).isNull()
        assertThat(session.get()).isNull()
    }

    @Test
    fun `the last sign-in asked wins, even when the one before answers after it`() = accounts { session ->
        val gate = CompletableDeferred<Unit>().also { gates[old.first] = it }
        val before = async { runCatching { session.signIn(old.first, old.second) } }
        runCurrent()

        session.signIn(new.first, new.second)
        gate.complete(Unit)

        assertThat(before.await().isFailure).isTrue()
        assertThat(store.pair).isEqualTo(new)
        assertThat(session.get()).isEqualTo("new@example.test #2")
    }

    @Test
    fun `a session is renewed a minute before its end, counted from its reception`() = accounts { session ->
        lifetime = 30 * MINUTE
        session.get()
        advanceTimeBy(29 * MINUTE - 1)
        session.get()
        assertThat(logins).hasSize(1)

        advanceTimeBy(1)
        session.get()
        assertThat(logins).hasSize(2)
    }

    @Test
    fun `a lifetime comes from the token's own dates, not from a wrong clock`() {
        val wrongClock = { 0L }
        assertThat(AccountSession.lifetimeOf(fakeJwt("a", iat = 1_800_000_000, exp = 1_800_001_800), wrongClock)).isEqualTo(30 * MINUTE)
        // Without iat only the device's date can tell.
        assertThat(AccountSession.lifetimeOf(fakeJwt("a", iat = null, exp = 1_800_001_800)) { 1_800_000_000_000 }).isEqualTo(30 * MINUTE)
        assertThat(AccountSession.lifetimeOf("not a jwt", wrongClock)).isEqualTo(15 * MINUTE)
        // A device ahead: the token would be over at once, and every request would sign in again.
        for (ahead in listOf(1_800_001_800_000 - 30_000, 1_800_001_800_000, 1_900_000_000_000)) {
            assertThat(AccountSession.lifetimeOf(fakeJwt("a", iat = null, exp = 1_800_001_800)) { ahead }).isEqualTo(15 * MINUTE)
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}

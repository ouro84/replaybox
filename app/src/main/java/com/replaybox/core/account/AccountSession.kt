package com.replaybox.core.account

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * The session (token) of a Provider account, one sign-in for everyone who needs it: replay, Direct,
 * several screens. [S] is what the broadcaster's sign-in gives.
 *
 * A renewal runs in [scope]: a caller that leaves (a zap) neither stops it nor loses its result. A
 * refused password is not sent again by itself, since repeated refusals lock the account.
 *
 * The [authenticate] errors reach the callers as they are, the same instance each time one is told
 * again from memory ([AccountException.firstCount]); nothing here logs.
 */
class AccountSession<S : Any>(
    private val store: StoredCredentials,
    private val scope: CoroutineScope,
    /** Milliseconds that never jump: the device's date can be wrong. */
    private val elapsed: () -> Long,
    private val authenticate: suspend (email: String, password: String) -> Fresh<S>,
) {
    /** A new session, valid [lifetimeMs] from now. */
    class Fresh<S>(val session: S, val lifetimeMs: Long)

    private class Held<S>(val session: S, val since: Long, val until: Long)

    /** [until] null: for as long as these credentials are the stored ones. */
    private class Refusal(val credentials: Pair<String, String>, val error: AccountException, val until: Long?)

    // Everything mutable below is guarded by `this`.
    private var held: Held<S>? = null
    private var refusal: Refusal? = null

    /** Gives null when the account changed meanwhile: its result says nothing of the new one. */
    private var renewal: Deferred<Result<S>?>? = null

    /** Changes with the stored account. */
    private var account = 0

    /** Changes with every sign-in asked by the viewer, and with every sign-out. */
    private var asked = 0

    /**
     * Signs in with new credentials, whatever was refused before, and stores them once the
     * broadcaster accepts them; until then the stored account stays. The last one asked wins.
     */
    suspend fun signIn(email: String, password: String) {
        val mine = synchronized(this) { ++asked }
        val fresh = try {
            authenticate(email, password)
        } catch (error: AccountException) {
            synchronized(this) { if (store.read() == email to password) remember(email to password, error) }
            throw error
        }
        coroutineContext.ensureActive()
        synchronized(this) {
            if (asked != mine) throw AccountException(AccountFailure.NOT_SIGNED_IN, "sign-in replaced by a later one or a sign-out")
            store.save(email, password)
            changeAccount()
            hold(fresh)
        }
    }

    fun signOut() = synchronized(this) {
        asked++
        store.clear()
        changeAccount()
    }

    /**
     * The current session, signing in when there is none left; null without an account. [refused] is
     * the session the broadcaster just turned down: it is renewed, unless someone else did it
     * already or it is under a minute old, when a new one would be refused as well.
     */
    suspend fun get(refused: S? = null): S? {
        while (true) {
            val running = synchronized(this) {
                val credentials = store.read() ?: return null
                val now = elapsed()
                held?.let { if (now + MARGIN_MS < it.until && (it.session != refused || now - it.since < YOUNG_MS)) return it.session }
                refusal?.let { if (it.credentials == credentials && (it.until == null || now < it.until)) throw it.error }
                renewal?.takeIf { it.isActive } ?: renew(credentials)
            }
            running.await()?.let { return it.getOrThrow() }
        }
    }

    private fun renew(credentials: Pair<String, String>): Deferred<Result<S>?> {
        val mine = account
        return scope.async<Result<S>?> {
            val outcome = runCatching { authenticate(credentials.first, credentials.second) }
            synchronized(this@AccountSession) {
                if (account != mine) return@async null
                outcome.onSuccess(::hold).onFailure { remember(credentials, it) }
            }
            outcome.map { it.session }
        }.also { renewal = it }
    }

    private fun hold(fresh: Fresh<S>) {
        val now = elapsed()
        held = Held(fresh.session, now, now + fresh.lifetimeMs)
        refusal = null
    }

    private fun remember(credentials: Pair<String, String>, error: Throwable) {
        if (error !is AccountException) return
        when (error.failure) {
            AccountFailure.INVALID_CREDENTIALS -> refusal = Refusal(credentials, error, until = null)
            AccountFailure.ACCOUNT_LOCKED -> refusal = Refusal(credentials, error, until = elapsed() + LOCKED_MS)
            // An unknown code may be one more way to refuse the password.
            AccountFailure.REJECTED -> refusal = Refusal(credentials, error, until = elapsed() + REJECTED_MS)
            else -> Unit
        }
    }

    private fun changeAccount() {
        account++
        held = null
        refusal = null
        renewal = null
    }

    companion object {
        /** Renewed this long before its end. */
        const val MARGIN_MS = 60_000L
        const val YOUNG_MS = 60_000L

        /** How long a locked account is left alone. */
        const val LOCKED_MS = 15 * 60_000L

        /** How long a sign-in refused for an unknown reason is not tried again. */
        const val REJECTED_MS = 5 * 60_000L

        /**
         * [token]'s lifetime: from its own dates, else against the device's, else a cautious guess.
         * A device ahead of the token would leave it no use, and make every request sign in again.
         */
        fun lifetimeOf(token: String, wallClock: () -> Long): Long =
            Jwt.lifetime(token) ?: Jwt.expiry(token)?.let { it - wallClock() }?.takeIf { it > MARGIN_MS } ?: DEFAULT_LIFETIME_MS

        private const val DEFAULT_LIFETIME_MS = 15 * 60_000L
    }
}

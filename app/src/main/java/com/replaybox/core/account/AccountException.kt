package com.replaybox.core.account

import java.util.concurrent.atomic.AtomicBoolean

/** Why a Provider account step failed, as Paramètres and the player explain it (in French, by the UI). */
enum class AccountFailure {
    /** The broadcaster rejected the e-mail / password pair. */
    INVALID_CREDENTIALS,

    /** Too many attempts: the broadcaster locked the account for a while. */
    ACCOUNT_LOCKED,

    /** The broadcaster refused the sign-in for another reason; [AccountException.code] says which. */
    REJECTED,

    /** No credentials are stored (signed out meanwhile). */
    NOT_SIGNED_IN,

    /** Signed in, but the account gives no access to this content (offer or area). */
    NOT_ALLOWED,

    /** The broadcaster's service answered something unusable (HTTP error, missing field). */
    SERVICE,
}

/**
 * An account step failure. [message] is English, short and free of credentials, tokens and
 * user ids: it reaches logs and the on-box Santé. The UI picks its French text from [failure].
 */
open class AccountException(
    val failure: AccountFailure,
    message: String,
    /** Broadcaster error code or HTTP status, when there is one. */
    val code: String? = null,
) : Exception(message) {

    private val counted = AtomicBoolean()

    /**
     * True for the first caller only. Santé counts each attempt once: [AccountSession] gives the same
     * error to everyone who waited for a sign-in, and again for as long as it remembers it.
     */
    fun firstCount(): Boolean = counted.compareAndSet(false, true)

    /**
     * The account itself is refused, or missing: asking again changes nothing and the broadcaster's
     * service works. [AccountFailure.REJECTED] is not one: it also covers unknown error codes.
     */
    val accountRefused: Boolean
        get() = when (failure) {
            AccountFailure.INVALID_CREDENTIALS, AccountFailure.ACCOUNT_LOCKED,
            AccountFailure.NOT_SIGNED_IN, AccountFailure.NOT_ALLOWED,
            -> true
            AccountFailure.REJECTED, AccountFailure.SERVICE -> false
        }
}

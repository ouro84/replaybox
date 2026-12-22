package com.replaybox.core.account

/**
 * The account a Provider needs (TF1+, M6+), as Paramètres sees it.
 * Credentials stay in the Provider's [CredentialStore]; nothing here logs them.
 */
interface ProviderAccount {
    fun storedEmail(): String?

    fun hasCredentials(): Boolean

    /**
     * Signs in, then stores the credentials: a failure throws an [AccountException] (or an
     * IOException) and leaves the stored account as it was. Always asks the broadcaster, even after
     * a refusal. Cancelling it stores nothing.
     */
    suspend fun signIn(email: String, password: String)

    fun signOut()
}

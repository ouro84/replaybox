package com.replaybox.provider.rmc

import android.os.SystemClock
import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.account.StoredCredentials
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient

class RmcAuth(
    private val store: StoredCredentials,
    scope: CoroutineScope,
    private val client: OkHttpClient = RmcHttp.defaultClient(),
    elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : ProviderAccount {
    override fun hasCredentials(): Boolean = store.read() != null
    override fun storedEmail(): String? = store.read()?.first
    override suspend fun signIn(email: String, password: String) = TODO("RMC+ sign-in")
    override fun signOut() = store.clear()
    suspend fun token(refused: String? = null): String? = TODO("RMC+ sign-in")
}

package com.replaybox.core.data

import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.model.LiveChannelId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * [account] as Paramètres uses it, with the Direct following it: signing in lists [channels], signing
 * out removes them at once, from the device too. Runs in [scope]: the page may close meanwhile.
 */
class LiveAccount(
    private val account: ProviderAccount,
    private val channels: Set<LiveChannelId>,
    private val catalog: () -> LiveCatalog,
    private val scope: CoroutineScope,
) : ProviderAccount by account {

    override suspend fun signIn(email: String, password: String) {
        account.signIn(email, password)
        scope.launch { catalog().refresh(force = true) }
    }

    /** The account first: a refresh that starts now must no longer find it. */
    override fun signOut() {
        account.signOut()
        scope.launch {
            catalog().forget(channels)
            catalog().refresh(force = true)
        }
    }
}

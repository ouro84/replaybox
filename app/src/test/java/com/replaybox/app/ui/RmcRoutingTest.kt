package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.R
import com.replaybox.core.account.MemoryCredentials
import com.replaybox.core.google.FakeHttp
import com.replaybox.provider.rmc.RmcAuth
import com.replaybox.provider.rmc.RmcProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Test

/** The RMC+ replay in the app: there with its account, gone without, as M6+. */
class RmcRoutingTest {

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val m6 = account()
    private val rmc = account()

    private class Account(val store: MemoryCredentials, val auth: RmcAuth)

    private fun account() = MemoryCredentials().let { Account(it, RmcAuth(it, scope, FakeHttp().client, elapsed = { 0 }, wallClock = { 0 })) }

    @After
    fun tearDown() = scope.cancel()

    private fun listed() = withAccount(m6.auth to listOf("m6", "w9"), rmc.auth to listOf(RmcProvider.CHANNEL_ID))

    private fun chips() = GenreFilters.available(
        ProviderGroups.of(m6.auth, m6.auth, rmc.auth) { account, _ -> account },
        listOf("tf1") + listed() + "arte",
    ).map { it.groupId }

    @Test
    fun `RMC+ comes and goes with its account, without a restart`() {
        assertThat(listed()).isEmpty()
        assertThat(chips()).containsExactly(null, "tf1", "arte").inOrder()

        rmc.store.pair = "someone@example.test" to "pw-123456"
        assertThat(listed()).containsExactly("rmcplus")
        assertThat(chips()).containsExactly(null, "tf1", "rmc", "arte").inOrder()

        rmc.auth.signOut()
        assertThat(listed()).isEmpty()
        assertThat(chips()).containsExactly(null, "tf1", "arte").inOrder()
    }

    @Test
    fun `each account opens its own Chaines alone`() {
        m6.store.pair = "someone@example.test" to "pw-123456"
        assertThat(listed()).containsExactly("m6", "w9").inOrder()
        rmc.store.pair = "someone@example.test" to "pw-123456"
        assertThat(listed()).containsExactly("m6", "w9", "rmcplus").inOrder()
    }

    @Test
    fun `its ids go to RMC+, the others where they went`() {
        for (id in listOf("rmc:12469", "rmc:12469:2", "rmc:80049")) assertThat(groupOfId(id)).isEqualTo(ProviderGroups.RMC)
        assertThat(groupOfId("80049")).isEqualTo(ProviderGroups.TF1)
        assertThat(groupOfId("m6:1")).isEqualTo(ProviderGroups.M6)
    }

    @Test
    fun `its chip and its account have their own name`() {
        assertThat(filterLabel(ProviderGroups.RMC)).isEqualTo(R.string.filter_rmc)
        assertThat(filterLabel(ProviderGroups.M6)).isEqualTo(R.string.filter_m6)
        assertThat(listOf("rmc:80049", "m6:m6replay:clip_1", "13847129").map(::accountNameOf)).containsExactly("RMC+", "M6+", "TF1+").inOrder()
    }
}

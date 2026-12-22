package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.account.ProviderAccount
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import com.replaybox.provider.api.LiveSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

/** Signing in and out of an account whose Chaînes are in the Direct, over the real [LiveCatalog]. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveAccountTest {

    private class FakeAccount(var signedIn: Boolean) : ProviderAccount {
        var refusal: AccountException? = null
        override fun storedEmail(): String? = null
        override fun hasCredentials() = signedIn
        override suspend fun signIn(email: String, password: String) {
            refusal?.let { throw it }
            signedIn = true
        }
        override fun signOut() {
            signedIn = false
        }
    }

    /** LCI for everyone, TF1 with the account. */
    private inner class Source : LiveSource {
        override val groupId = "tf1"
        override suspend fun liveChannels(): List<LiveChannel> {
            listings++
            gate?.await()
            if (offline) throw IOException("offline")
            // Read after the answer, as Tf1LiveSource and M6LiveSource do.
            return listOfNotNull(channel("tf1", 1).takeIf { account.signedIn }, channel("lci", 15))
        }
        override suspend fun offers(channel: LiveChannelId) = channel.value == "lci" || account.signedIn
        override suspend fun liveStream(channel: LiveChannelId) = Stream("https://cdn.example", StreamType.DASH)
    }

    /** France TV: no account, and slower than the others when [slow] is set. */
    private inner class Slow : LiveSource {
        override val groupId = "francetv"
        override suspend fun liveChannels(): List<LiveChannel> {
            slow?.await()
            return listOf(channel("france-2", 2))
        }
        override suspend fun liveStream(channel: LiveChannelId) = Stream("https://cdn.example", StreamType.DASH)
    }

    private class FakeStore(var saved: Map<String, List<LiveChannel>> = emptyMap()) : LiveChannelStore {
        override fun read() = saved
        override fun write(channels: Map<String, List<LiveChannel>>) {
            saved = channels
        }
    }

    private val account = FakeAccount(signedIn = false)
    private val store = FakeStore()
    private var gate: CompletableDeferred<Unit>? = null
    private var slow: CompletableDeferred<Unit>? = null
    private var offline = false
    private var listings = 0

    private fun channel(id: String, number: Int) = LiveChannel(LiveChannelId(id), id, number, logoUrl = null, now = null)

    private fun live(withFranceTv: Boolean = false, body: suspend TestScope.(LiveCatalog, LiveAccount) -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val background = CoroutineScope(dispatcher + Job())
        try {
            val sources = if (withFranceTv) listOf(Slow(), Source()) else listOf(Source())
            val catalog = LiveCatalog(sources, store, background, { currentTime }, { currentTime }, dispatcher)
            catalog.refresh()
            body(catalog, LiveAccount(account, setOf(LiveChannelId("tf1")), { catalog }, background))
        } finally {
            background.cancel()
        }
    }

    private fun LiveCatalog.ids() = channels.value.map { it.id.value }

    @Test
    fun `signing in lists the Chaines at once, within the minute of the last refresh`() = live { catalog, live ->
        assertThat(catalog.ids()).containsExactly("lci")

        live.signIn("someone@example.test", "pw")
        runCurrent()

        assertThat(catalog.ids()).containsExactly("tf1", "lci").inOrder()
    }

    @Test
    fun `a refused sign-in passes through and asks nothing`() = live { catalog, live ->
        account.refusal = AccountException(AccountFailure.INVALID_CREDENTIALS, "refused")

        val error = runCatching { live.signIn("someone@example.test", "bad") }.exceptionOrNull()
        runCurrent()

        assertThat(error).isSameInstanceAs(account.refusal)
        assertThat(listings).isEqualTo(1)
        assertThat(catalog.ids()).containsExactly("lci")
    }

    @Test
    fun `signing out removes them from the list and the device, offline too`() {
        account.signedIn = true
        live { catalog, live ->
            assertThat(catalog.ids()).containsExactly("tf1", "lci").inOrder()
            offline = true

            live.signOut()
            runCurrent()

            assertThat(live.hasCredentials()).isFalse()
            assertThat(catalog.ids()).containsExactly("lci")
            assertThat(store.saved.getValue("tf1").map { it.id.value }).containsExactly("lci")
        }
    }

    @Test
    fun `signing out does not wait for a refresh under way, which brings nothing back`() {
        account.signedIn = true
        live { catalog, live ->
            gate = CompletableDeferred()
            val refresh = launch { catalog.refresh(force = true) }
            runCurrent()

            live.signOut()
            runCurrent()
            assertThat(catalog.ids()).containsExactly("lci")

            gate!!.complete(Unit)
            runCurrent()
            refresh.join()
            assertThat(catalog.ids()).containsExactly("lci")
        }
    }

    @Test
    fun `a slower source does not bring them back, nor does the next launch`() {
        account.signedIn = true
        live(withFranceTv = true) { catalog, live ->
            assertThat(catalog.ids()).containsExactly("tf1", "france-2", "lci").inOrder()
            gate = CompletableDeferred()
            slow = CompletableDeferred()
            val refresh = launch { catalog.refresh(force = true) }
            runCurrent()

            live.signOut()
            runCurrent()
            // TF1+ answers late, France TV not yet: the refresh is still under way.
            gate!!.complete(Unit)
            runCurrent()
            assertThat(refresh.isCompleted).isFalse()
            assertThat(catalog.ids()).containsExactly("france-2", "lci").inOrder()

            slow!!.complete(Unit)
            runCurrent()
            refresh.join()
            assertThat(catalog.ids()).containsExactly("france-2", "lci").inOrder()
        }
        // The next launch, before any answer.
        runTest {
            val background = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
            val next = LiveCatalog(listOf(Slow(), Source()), store, background, { currentTime }, { currentTime }, StandardTestDispatcher(testScheduler))
            runCurrent()
            assertThat(next.ids()).containsExactly("france-2", "lci").inOrder()
            background.cancel()
        }
    }

    @Test
    fun `a sign-out the process did not finish holds at the next launch`() {
        store.saved = mapOf("tf1" to listOf(channel("tf1", 1), channel("lci", 15)))
        offline = true
        live { catalog, _ ->
            assertThat(catalog.ids()).containsExactly("lci")
            assertThat(store.saved.getValue("tf1").map { it.id.value }).containsExactly("lci")
        }
    }

    @Test
    fun `out then in again ends with the Chaines`() {
        account.signedIn = true
        live { catalog, live ->
            live.signOut()
            live.signIn("someone@example.test", "pw")
            runCurrent()

            assertThat(catalog.ids()).containsExactly("tf1", "lci").inOrder()
        }
    }
}

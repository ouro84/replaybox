package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.profile.Profile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class LastLiveChannelsTest {

    private class FakeStore(var saved: Map<String, LiveChannelId> = emptyMap()) : LastLiveChannelStore {
        override fun read() = saved
        override fun write(channels: Map<String, LiveChannelId>) {
            saved = channels
        }
    }

    private val anna = Profile("anna", "Anna", colorIndex = 0)
    private val foyer = Profile("foyer", "Foyer", colorIndex = 1)
    private val arte = LiveChannelId("arte")
    private val lci = LiveChannelId("lci")

    private val current = MutableStateFlow(foyer)

    /** Empty until the Profils are read, as in ProfileRepository. */
    private val profiles = MutableStateFlow(emptyList<Profile>())

    private fun TestScope.channels(store: LastLiveChannelStore) =
        LastLiveChannels(store, current, profiles, backgroundScope, StandardTestDispatcher(testScheduler))

    @Test
    fun `each Profile keeps its own last Chaîne, across restarts`() = runTest {
        val store = FakeStore()
        profiles.value = listOf(foyer, anna)
        val before = channels(store)
        before.played(arte)
        current.value = anna
        before.played(lci)
        runCurrent()

        val after = channels(store)
        runCurrent()

        assertThat(after.byProfile.value).containsExactly("foyer", arte, "anna", lci)
    }

    @Test
    fun `awaitRestored waits for a slow read, so the last Chaîne is known after it`() = runTest {
        val slowDisk = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                backgroundScope.launch {
                    delay(500)
                    block.run()
                }
            }
        }
        val last = LastLiveChannels(FakeStore(mapOf("foyer" to lci)), current, profiles, backgroundScope, slowDisk)

        last.awaitRestored()

        assertThat(last.byProfile.value["foyer"]).isEqualTo(lci)
        assertThat(currentTime).isEqualTo(500)
    }

    @Test
    fun `a read that fails or hangs holds nobody back`() = runTest {
        val broken = object : LastLiveChannelStore {
            override fun read(): Map<String, LiveChannelId> = throw IllegalStateException("unreadable")
            override fun write(channels: Map<String, LiveChannelId>) = Unit
        }
        val failed = channels(broken)
        failed.awaitRestored()
        assertThat(failed.byProfile.value).isEmpty()
        // Still remembers what plays from now on.
        failed.played(arte)
        assertThat(failed.byProfile.value["foyer"]).isEqualTo(arte)

        // A disk that never answers: nothing given to it ever runs.
        val never = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        }
        val stuck = LastLiveChannels(FakeStore(), current, profiles, backgroundScope, never)
        stuck.awaitRestored()
        assertThat(currentTime).isEqualTo(LastLiveChannels.RESTORE_WAIT_MS)
    }

    @Test
    fun `a Chaîne that plays shows at once, and counts as a play even when it is the same one`() = runTest {
        val last = channels(FakeStore())
        assertThat(last.plays).isEqualTo(0)

        last.played(arte)
        assertThat(last.byProfile.value["foyer"]).isEqualTo(arte)
        last.played(arte)

        assertThat(last.plays).isEqualTo(2)
    }

    @Test
    fun `a Chaîne played before the stored ones are read wins over its Profile's, and loses no other`() = runTest {
        val store = FakeStore(mapOf("foyer" to arte, "anna" to arte))
        val last = channels(store)

        last.played(lci)
        runCurrent()

        assertThat(last.byProfile.value).containsExactly("foyer", lci, "anna", arte)
        assertThat(store.saved).containsExactly("foyer", lci, "anna", arte)
    }

    @Test
    fun `a deleted Profile takes its last Chaîne with it, on the device too`() = runTest {
        val store = FakeStore(mapOf("foyer" to arte, "anna" to lci))
        val last = channels(store)
        runCurrent()
        // The Profils are not read yet: nobody was deleted.
        assertThat(store.saved).hasSize(2)

        profiles.value = listOf(foyer, anna)
        runCurrent()
        assertThat(store.saved).hasSize(2)
        // Deleted here, or by a Synchro: either way the Profile leaves the list.
        profiles.value = listOf(foyer)
        runCurrent()

        assertThat(last.byProfile.value).containsExactly("foyer", arte)
        assertThat(store.saved).containsExactly("foyer", arte)
    }

    @Test
    fun `a Profile deleted while the app was closed leaves nothing behind`() = runTest {
        val store = FakeStore(mapOf("foyer" to arte, "gone" to lci))
        profiles.value = listOf(foyer)
        channels(store)
        runCurrent()

        assertThat(store.saved).containsExactly("foyer", arte)
    }

    @Test
    fun `a Chaîne still playing for a Profile just deleted is not remembered`() = runTest {
        val store = FakeStore()
        profiles.value = listOf(foyer)
        current.value = anna
        val last = channels(store)
        runCurrent()

        last.played(arte)
        runCurrent()

        assertThat(last.byProfile.value).isEmpty()
        assertThat(store.saved).isEmpty()
    }
}

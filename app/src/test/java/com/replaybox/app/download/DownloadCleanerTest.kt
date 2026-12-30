package com.replaybox.app.download

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadCleanerTest {
    @get:Rule val folder = TemporaryFolder()
    private val store by lazy { DownloadStore(File(folder.root, "d.json")) }
    private val changes = MutableStateFlow(0)
    private val profiles = MutableSharedFlow<Set<String>>(replay = 1)
    private val playing = MutableStateFlow<String?>(null)
    private var watched = emptyMap<String, Map<String, Long>>()
    private val queue = object : DownloadQueue {
        override val states = MutableStateFlow<Map<String, QueueState>?>(emptyMap())
        override fun add(episodeId: String) = Unit
        override fun remove(episodeId: String) = Unit
        override fun start() = Unit
    }

    private fun CoroutineScope.cleaner() = launch {
        val downloads = Downloads(store, queue, this@cleaner, renew = { error("unused") }) { 0 }
        DownloadCleaner(store, downloads, changes, { watched }, profiles, playing, now = { 1_000 }).run()
    }

    private fun TestScope.kept(): List<String> {
        runCurrent()
        return store.records.value.map { it.episodeId }
    }

    private fun put(id: String) = store.put(DownloadRecord(id, "s", "P", "E", owners = listOf("foyer"), addedAt = 1, completedAt = 2))

    @Test fun `gone once watched, but after the player is left`() = runTest(UnconfinedTestDispatcher()) {
        put("a"); put("b"); profiles.emit(setOf("foyer"))
        val job = cleaner()
        playing.value = "a"
        watched = mapOf("a" to mapOf("foyer" to 500L)); changes.value++
        assertThat(kept()).containsExactly("a", "b")
        playing.value = null
        assertThat(kept()).containsExactly("b")
        job.cancel()
    }

    @Test fun `nothing goes before the Profiles are read`() = runTest(UnconfinedTestDispatcher()) {
        put("a")
        val job = cleaner()
        changes.value++
        assertThat(kept()).containsExactly("a")
        profiles.emit(setOf("other"))
        assertThat(kept()).isEmpty()
        job.cancel()
    }
}

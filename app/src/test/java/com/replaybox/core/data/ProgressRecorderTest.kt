package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.profile.Profiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * Leaving the player cancels its screen scope at once: the last Progression
 * write must outlive it (it used to be cancelled mid-write).
 */
class ProgressRecorderTest {

    /** A DAO whose writes take time, like Room on its IO executor. */
    private class SlowDao : CatalogDao by FakeCatalogDao() {
        val saved = HashMap<String, ProgressEntity>()
        override suspend fun putProgress(progress: ProgressEntity) {
            delay(50)
            saved[progress.episodeId] = progress
        }
    }

    @Test
    fun `the last save survives the cancelled screen scope`() = runBlocking {
        val dao = SlowDao()
        val recorder = ProgressRecorder(CatalogStore(dao) { 1_000L }, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        val screen = CoroutineScope(Job() + Dispatchers.Default)

        var write: Job? = null
        screen.launch { write = recorder.record(Profiles.FOYER_ID, EpisodeId("e1"), 754, 3600, null) }.join()
        screen.cancel()
        write!!.join()

        assertThat(dao.saved["e1"]?.positionSeconds).isEqualTo(754)
    }

    @Test
    fun `the playhead lands in the profile that opened the player`() = runBlocking<Unit> {
        val dao = FakeCatalogDao()
        var current = "anna"
        val recorder = ProgressRecorder(CatalogStore(dao, currentProfileId = { current }) { 1_000L }, CoroutineScope(Dispatchers.Unconfined))
        current = "zoe"

        recorder.record("anna", EpisodeId("e1"), 754, 3600, null).join()

        assertThat(dao.progress("anna", "e1")?.positionSeconds).isEqualTo(754)
        assertThat(dao.progress("zoe", "e1")).isNull()
    }

    @Test
    fun `a playhead for a deleted profile is dropped`() = runBlocking<Unit> {
        val dao = FakeCatalogDao()
        val catalog = CatalogStore(dao, currentProfileId = { "anna" }, isLiveProfile = { it != "gone" }) { 1_000L }
        val recorder = ProgressRecorder(catalog, CoroutineScope(Dispatchers.Unconfined))

        recorder.record("gone", EpisodeId("e1"), 754, 3600, null).join()

        assertThat(dao.progressRows).isEmpty()
    }
}

package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.FakeCatalogDao
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.ShowId
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * « À suivre » where an account is missing: the Épisode was started on another device and came with the
 * Synchro, or the account was signed out here.
 */
class HomeUpNextTest {
    private var now = 1_000_000L
    private val catalog = CatalogStore(FakeCatalogDao()) { now }

    private suspend fun start(episode: String, show: String) {
        now += 1_000
        catalog.saveProgress(EpisodeId(episode), 600, 3600, ProgressContext(ShowId(show), show, episode, null))
    }

    private suspend fun shown(listed: List<String>, kept: Set<String> = emptySet()) =
        homeUpNext(catalog, listed, kept).map { it.episodeId.value }

    @Test
    fun `an Episode in progress shows only with the account it needs`() = runBlocking<Unit> {
        start("tf1-e", "tf1-s")
        start(M6_EPISODE, "m6:s")
        start(RMC_EPISODE, "rmc:s")

        assertThat(shown(OPEN)).containsExactly("tf1-e")
        assertThat(shown(OPEN + M6)).containsExactly(M6_EPISODE, "tf1-e").inOrder()
        assertThat(shown(OPEN + RMC)).containsExactly(RMC_EPISODE, "tf1-e").inOrder()
        // Nothing was forgotten meanwhile: signing in brings both back.
        assertThat(shown(OPEN + M6 + RMC)).containsExactly(RMC_EPISODE, M6_EPISODE, "tf1-e").inOrder()
    }

    @Test
    fun `a downloaded Episode still shows, it plays without the account`() = runBlocking<Unit> {
        start(M6_EPISODE, "m6:s")
        start("m6:m6replay:other", "m6:other")

        assertThat(shown(OPEN, kept = setOf(M6_EPISODE))).containsExactly(M6_EPISODE)
    }

    @Test
    fun `the downloaded Episode shows under a newer one of its Programme that waits for the account`() = runBlocking<Unit> {
        start(M6_EPISODE, "m6:s")
        start("m6:m6replay:newer", "m6:s")

        assertThat(shown(OPEN, kept = setOf(M6_EPISODE))).containsExactly(M6_EPISODE)
    }

    @Test
    fun `the hidden ones take no place on the rail`() = runBlocking<Unit> {
        start("tf1-e", "tf1-s")
        repeat(CatalogStore.RESUME_LIMIT) { start("m6:m6replay:$it", "m6:$it") }

        assertThat(shown(OPEN)).containsExactly("tf1-e")
    }

    @Test
    fun `what needs no account shows even when its Chaine is not listed`() = runBlocking<Unit> {
        start("ftv::e", "ftv::s")
        start("arte:e", "arte:s")
        start("tv5:e", "tv5:s")

        assertThat(shown(listOf("tf1"))).containsExactly("tv5:e", "arte:e", "ftv::e").inOrder()
    }

    private companion object {
        val OPEN = listOf("tf1", "france-2", "arte", "tv5mondeplus")
        val M6 = listOf("m6", "w9")
        val RMC = listOf("rmcplus")
        const val M6_EPISODE = "m6:m6replay:clip"
        const val RMC_EPISODE = "rmc:e"
    }
}

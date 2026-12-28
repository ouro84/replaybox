package com.replaybox.core.download

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.download.DownloadCleanup.Leaving
import org.junit.Test

class DownloadCleanupTest {
    private val hour = 3_600_000L
    private fun record(id: String, vararg owners: String) =
        DownloadRecord(id, "s", "P", "E", owners = owners.toList(), addedAt = 100, completedAt = 200)

    private fun leaving(
        vararg records: DownloadRecord,
        watched: Map<String, Map<String, Long>> = emptyMap(),
        profiles: Set<String> = setOf("foyer", "lea"),
        playing: String? = null,
        now: Long = 1_000,
    ) = DownloadCleanup.leaving(records.toList(), watched, profiles, playing, now)

    @Test fun `each Profile leaves once it has watched it`() {
        assertThat(leaving(record("a", "foyer", "lea"), record("b", "foyer"), watched = mapOf("a" to mapOf("lea" to 500L))))
            .containsExactly(Leaving("lea", "a"))
    }

    @Test fun `watched before it was asked for, it stays`() {
        val shared = record("a", "foyer", "lea").copy(since = mapOf("lea" to 600))
        assertThat(leaving(record("a", "foyer"), watched = mapOf("a" to mapOf("foyer" to 99L)))).isEmpty()
        assertThat(leaving(shared, watched = mapOf("a" to mapOf("lea" to 500L)))).isEmpty()
        assertThat(leaving(shared, watched = mapOf("a" to mapOf("lea" to 600L)))).containsExactly(Leaving("lea", "a"))
    }

    @Test fun `never the one that plays`() {
        val over = record("a", "foyer").copy(availableUntil = 10)
        assertThat(leaving(over, watched = mapOf("a" to mapOf("foyer" to 500L)), playing = "a")).isEmpty()
        assertThat(leaving(over)).containsExactly(Leaving("foyer", "a"))
    }

    @Test fun `the end of the replay takes it from everyone`() {
        val record = record("a", "foyer", "lea").copy(availableUntil = 1_000)
        assertThat(leaving(record, now = 999)).isEmpty()
        assertThat(leaving(record, now = 1_000)).containsExactly(Leaving("foyer", "a"), Leaving("lea", "a"))
    }

    @Test fun `72 h after the download for Arte, sooner when the replay ends`() {
        val arte = record("arte:1", "foyer")
        assertThat(DownloadCleanup.endsAt(arte)).isEqualTo(200 + 72 * hour)
        assertThat(DownloadCleanup.endsAt(arte.copy(availableUntil = 5))).isEqualTo(5)
        assertThat(DownloadCleanup.endsAt(arte.copy(completedAt = null))).isNull()
        assertThat(DownloadCleanup.endsAt(record("m6:x", "foyer"))).isNull()
    }

    @Test fun `a deleted Profile takes its own only`() {
        assertThat(leaving(record("a", "foyer", "gone"), record("b", "gone"))).containsExactly(Leaving("gone", "a"), Leaving("gone", "b"))
    }
}

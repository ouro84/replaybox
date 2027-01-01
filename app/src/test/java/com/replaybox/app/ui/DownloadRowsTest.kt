package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.app.download.DownloadItem
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.data.FreshnessBadge
import com.replaybox.core.download.DownloadFailure
import com.replaybox.core.download.DownloadOffer
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.EpisodeProgress
import org.junit.Test
import java.time.Instant

class DownloadRowsTest {
    private val now = Instant.parse("2026-12-28T12:00:00Z")
    private val noon = now.toEpochMilli()

    private fun item(id: String, status: DownloadStatus, owner: String = "me", bytes: Long = 0, change: DownloadRecord.() -> DownloadRecord = { this }) =
        DownloadItem(DownloadRecord("ftv::$id", "s", "P", id, durationSeconds = 3600, owners = listOf(owner), addedAt = 1).change(), status, bytes)

    private fun page(vararg items: DownloadItem, progress: Map<EpisodeId, EpisodeProgress> = emptyMap()) = DownloadRows.page(items.toList(), "me", progress, now)

    private fun episode(id: String, number: Int?) = Episode(EpisodeId("ftv::$id"), null, id, null, null, 3600, null, number = number)

    @Test fun `sizes read like an estimate`() {
        fun text(bytes: Long) = ByteSize.of(bytes).let { it.number + if (it.giga) " Go" else " Mo" }
        assertThat(listOf(0L, 400_000L, 21_800_000L, 643_000_000L, 996_000_000L, 2_040_000_000L, 3_260_000_000L, 11_900_000_000L).map(::text))
            .containsExactly("0 Mo", "1 Mo", "22 Mo", "640 Mo", "1 Go", "2 Go", "3,3 Go", "12 Go").inOrder()
    }

    @Test fun `each Profile sees its own, and what the others take`() {
        val page = page(
            item("a", DownloadStatus.Ready, bytes = 100),
            item("b", DownloadStatus.Running(45), bytes = 20),
            item("c", DownloadStatus.Ready, owner = "other", bytes = 7),
        )
        assertThat(page.ready.map { it.record.episodeTitle }).containsExactly("a")
        assertThat(page.running.map { it.record.episodeTitle }).containsExactly("b")
        assertThat(page.bytes).isEqualTo(120)
        assertThat(page.othersBytes).isEqualTo(7)
        // Its real weight once here, an estimate before.
        assertThat(page.ready.single().size).isEqualTo(100)
        assertThat(page.running.single().size).isEqualTo(450_000_000)
    }

    @Test fun `an Episode in progress says what is left, and one that leaves soon says when`() {
        val started = mapOf(EpisodeId("ftv::a") to EpisodeProgress(1800, 3600, watched = false), EpisodeId("ftv::b") to EpisodeProgress(3600, 3600, watched = true))
        val page = page(
            item("a", DownloadStatus.Ready) { copy(availableUntil = noon + 3 * 86_400_000L) },
            item("b", DownloadStatus.Ready),
            progress = started,
        )
        val (a, b) = page.ready
        assertThat(a.remainingSeconds).isEqualTo(1800)
        assertThat(a.watchedRatio).isEqualTo(0.5f)
        assertThat(a.badge).isEqualTo(FreshnessBadge.DaysLeft(3))
        // Asked for again after it was watched.
        assertThat(b.watchedRatio).isNull()
        assertThat(b.badge).isNull()
    }

    @Test fun `a licence that ended needs the network, or was refused`() {
        val source = DownloadSource("https://x/y.mpd", hls = false, tracks = emptyList(), licence = "k", licenceEndsAt = noon - 1)
        val page = page(
            item("a", DownloadStatus.Ready) { copy(source = source) },
            item("b", DownloadStatus.Ready) { copy(source = source, failure = DownloadFailure.REFUSED) },
            item("c", DownloadStatus.Failed(DownloadFailure.REFUSED)),
            item("d", DownloadStatus.Failed(DownloadFailure.NETWORK)),
        )
        assertThat(page.ready.map { it.licenceEnded to it.refused }).containsExactly(true to false, true to true).inOrder()
        assertThat(page.running.map { it.refused }).containsExactly(true, false).inOrder()
    }

    @Test fun `a whole Saison leaves out what is watched, here or refused`() {
        val episodes = listOf(episode("e5", 5), episode("e4", 4), episode("e3", 3), episode("e2", 2), episode("e1", 1))
        val season = DownloadRows.season(
            episodes,
            progress = mapOf(EpisodeId("ftv::e1") to EpisodeProgress(3600, 3600, watched = true)),
            items = listOf(item("e2", DownloadStatus.Ready), item("e3", DownloadStatus.Ready, owner = "other")),
            profileId = "me",
            refused = { it == "ftv::e5" },
        )!!
        // In play order; the other Profile's file weighs nothing more.
        assertThat(season.episodes.map { it.title }).containsExactly("e3", "e4").inOrder()
        assertThat(season.bytes).isEqualTo(450_000_000)
        assertThat(DownloadRows.season(episodes, emptyMap(), emptyList(), "me") { true }).isNull()
    }

    @Test fun `no Saison of TV5MONDE+ is offered`() {
        val episodes = listOf(episode("a", 1).copy(id = EpisodeId("tv5:1_7")), episode("b", 2).copy(id = EpisodeId("tv5:2_7")))
        assertThat(DownloadRows.season(episodes, emptyMap(), emptyList(), "me") { !DownloadOffer.allows(it) }).isNull()
    }

    @Test fun `without every number a Saison keeps the order of its page`() {
        val season = DownloadRows.season(listOf(episode("b", 2), episode("a", null)), emptyMap(), emptyList(), "me") { false }!!
        assertThat(season.episodes.map { it.title }).containsExactly("b", "a").inOrder()
    }
}

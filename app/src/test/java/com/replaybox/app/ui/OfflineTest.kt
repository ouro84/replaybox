package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.R
import com.replaybox.app.download.DownloadItem
import com.replaybox.app.download.DownloadStatus
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.download.DownloadSource
import com.replaybox.core.model.EpisodeId
import org.junit.Test

class OfflineTest {
    private val now = 1_000L

    private fun item(id: String, status: DownloadStatus = DownloadStatus.Ready, licenceEndsAt: Long? = null) = DownloadItem(
        DownloadRecord(
            id, "s", "P", id, owners = listOf("other"), addedAt = 1,
            source = DownloadSource("https://example.com/a.mpd", hls = false, tracks = emptyList(), licenceEndsAt = licenceEndsAt),
        ),
        status,
    )

    @Test fun `the player says why an Episode does not play without a network`() {
        assertThat(Offline.reason(null, now)).isEqualTo(R.string.player_offline_not_downloaded)
        assertThat(Offline.reason(item("a", DownloadStatus.Running(80)), now)).isEqualTo(R.string.player_offline_not_downloaded)
        assertThat(Offline.reason(item("a", licenceEndsAt = now), now)).isEqualTo(R.string.player_offline_licence)
        assertThat(Offline.reason(item("a"), now)).isEqualTo(R.string.player_error_playback)
    }

    @Test fun `it goes on only to an Episode whose file plays, whoever downloaded it`() {
        val items = listOf(item("a"), item("b", DownloadStatus.Waiting), item("c", licenceEndsAt = now), item("d", licenceEndsAt = now + 1))
        fun plays(id: String) = Offline.plays(EpisodeId(id), items, now)
        assertThat(listOf("a", "b", "c", "d", "e").filter(::plays)).containsExactly("a", "d")
        assertThat(Offline.plays(EpisodeId("a"), null, now)).isFalse()
    }

    @Test fun `out of reach, for want of a network or of its account, the next Episode plays from its file alone`() {
        val items = listOf(item("a"))
        assertThat(Offline.goesOn(EpisodeId("b"), items, now, reachable = true)).isTrue()
        assertThat(Offline.goesOn(EpisodeId("b"), items, now, reachable = false)).isFalse()
        assertThat(Offline.goesOn(EpisodeId("a"), items, now, reachable = false)).isTrue()
        // The box downloads nothing.
        assertThat(Offline.goesOn(EpisodeId("a"), null, now, reachable = false)).isFalse()
    }

    @Test fun `the kept Episodes are the ones whose file plays`() {
        val done = listOf(item("a"), item("c", licenceEndsAt = now), item("d", licenceEndsAt = now + 1)).map { it.record.copy(completedAt = 1) }
        assertThat(Offline.kept(done + item("b").record, now)).containsExactly("a", "d")
    }
}

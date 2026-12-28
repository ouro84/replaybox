package com.replaybox.app.download

import com.google.common.truth.Truth.assertThat
import com.replaybox.app.ui.TrackKind
import com.replaybox.app.ui.TrackRef
import org.junit.Test

class DownloadTracksTest {
    private fun video(index: Int, height: Int) = TrackRef(TrackKind.VIDEO, 0, index, null, null, height = height)
    private fun audio(group: Int, language: String, index: Int = 0, describes: Boolean = false) =
        TrackRef(TrackKind.AUDIO, group, index, language, null, describesVideo = describes)
    private fun text(group: Int, language: String, forced: Boolean = false) = TrackRef(TrackKind.TEXT, group, 0, language, null, forced = forced)

    private fun choose(vararg tracks: TrackRef, description: Boolean = false, roles: Boolean = false, bitrate: (TrackRef) -> Int = { 0 }) =
        DownloadTracks.choose(tracks.toList(), roles, description, bitrate)

    @Test fun `720 at most, and the best one of that height`() {
        val all = arrayOf(video(0, 576), video(1, 720), video(2, 720), video(3, 1080))
        assertThat(choose(*all) { if (it.index == 2) 1779 else 1664 }).containsExactly(video(2, 720))
    }

    @Test fun `only bigger ones, the smallest of them`() {
        assertThat(choose(video(0, 1080), video(1, 900))).containsExactly(video(1, 900))
    }

    @Test fun `French and the original version, the description on demand`() {
        val all = arrayOf(audio(1, "fr"), audio(2, "qaa"), audio(3, "qad"))
        assertThat(choose(*all)).containsExactly(audio(1, "fr"), audio(2, "qaa"))
        assertThat(choose(*all, description = true)).containsExactly(*all)
    }

    @Test fun `M6+ names its original version by its language`() {
        assertThat(choose(audio(1, "fr"), audio(2, "en"), audio(3, "de"))).containsExactly(audio(1, "fr"), audio(2, "en"))
    }

    @Test fun `Arte's original version, and not its clearer speech`() {
        fun named(group: Int, language: String, label: String) = TrackRef(TrackKind.AUDIO, group, 0, language, label)
        val french = named(1, "fr", "français"); val german = named(2, "de", "allemand"); val original = named(3, "en", "anglais (VO)")
        val clearer = named(4, "fr", "français (confort audio)")
        assertThat(choose(french, german, original, clearer, roles = true) { if (it == clearer) 200 else 100 }).containsExactly(french, original)
    }

    @Test fun `no French at all still has a sound`() {
        assertThat(choose(audio(1, "en"))).containsExactly(audio(1, "en"))
    }

    @Test fun `the best bitrate of the same sound`() {
        val low = audio(1, "fr", index = 0); val high = audio(1, "fr", index = 1)
        assertThat(choose(low, high) { if (it == high) 128 else 64 }).containsExactly(high)
    }

    @Test fun `French subtitles, hearing impaired and forced ones, no other language`() {
        val all = arrayOf(text(1, "fr"), text(2, "qsm"), text(3, "de"), text(4, "fr", forced = true))
        assertThat(choose(*all)).containsExactly(text(1, "fr"), text(2, "qsm"), text(4, "fr", forced = true))
    }
}

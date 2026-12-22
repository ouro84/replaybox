package com.replaybox.app.ui

import android.content.Context
import androidx.media3.common.C
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Media3 1.1.1 drops `enhances-speech-intelligibility` from HLS: the parser gives it its role back. */
@RunWith(RobolectricTestRunner::class)
class SpeechBoostHlsParsersTest {

    private val boost = C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY

    @Test
    fun `only the clearer-speech renditions get the role`() {
        val master = RecordedTracks.master("arte_master_documentary.m3u8")
        assertThat(master.audios.associate { it.name to (it.format.roleFlags and boost != 0) }).containsExactly(
            "français", false, "allemand", false, "français (confort audio)", true, "allemand (confort audio)", true,
        )
        assertThat(master.audios.map { it.format.language }).containsExactly("fr", "de", "fr", "de").inOrder()
        assertThat(master.subtitles).hasSize(4)
        assertThat(master.variants).isNotEmpty()
        assertThat(master.variants.map { it.videoGroupId to it.audioGroupId }.toSet()).contains(null to "audio_0")
    }

    @Test
    fun `other roles stay as Media3 reads them`() {
        for (name in listOf("arte_master_documentary.m3u8", "arte_master_film.m3u8")) {
            val ours = RecordedTracks.master(name)
            val media3 = RecordedTracks.master(name, DefaultHlsPlaylistParserFactory())
            assertThat(ours.audios.map { it.format.roleFlags and boost.inv() }).isEqualTo(media3.audios.map { it.format.roleFlags })
            assertThat(ours.audios.map { it.format.selectionFlags }).isEqualTo(media3.audios.map { it.format.selectionFlags })
            assertThat(ours.audios.map { it.url }).isEqualTo(media3.audios.map { it.url })
            assertThat(ours.subtitles.map { it.format }).isEqualTo(media3.subtitles.map { it.format })
            assertThat(ours.subtitles.map { it.format.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0 }).contains(true)
            assertThat(ours.variants.map { it.format }).isEqualTo(media3.variants.map { it.format })
        }
    }

    @Test
    fun `it reads replay HLS alone`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun factory(stream: Stream, live: Boolean = false) =
            PlayerSetup.mediaSourceFactory(context, stream, if (live) ({ 0L }) else null)
        val hls = Stream("https://cdn.example/a.m3u8", StreamType.HLS)
        assertThat(factory(hls)).isInstanceOf(HlsMediaSource.Factory::class.java)
        assertThat(factory(hls, live = true)).isNull()
        assertThat(factory(Stream("https://cdn.example/a.mpd", StreamType.DASH))).isNull()
        // Licences too, raw or wrapped in JSON.
        val licensed = hls.copy(licenseUrl = "https://licence.example/")
        assertThat(factory(licensed)).isNull()
        assertThat(factory(licensed.copy(licenseResponseField = "license"))).isNotInstanceOf(HlsMediaSource.Factory::class.java)
        // Side-loaded subtitles (France TV) are merged by ExoPlayer's own factory.
        assertThat(factory(hls.copy(subtitleUrl = "https://cdn.example/a.vtt"))).isNull()
    }
}

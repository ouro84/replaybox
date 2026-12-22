package com.replaybox.app.ui

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Media3 tracks to [TrackRef]s: what the Options panel and the start-up choices read. */
@RunWith(RobolectricTestRunner::class)
class TrackRefsTest {

    private fun group(support: IntArray, vararg formats: Format) = Tracks.Group(
        TrackGroup(*formats),
        /* adaptiveSupported = */ false,
        support,
        BooleanArray(formats.size),
    )

    private fun video(height: Int) = Format.Builder().setSampleMimeType("video/avc").setHeight(height).build()

    @Test
    fun `group and index point back into the player's tracks`() {
        val refs = Tracks(
            listOf(
                group(intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED), video(720), video(1080)),
                group(intArrayOf(C.FORMAT_HANDLED), Format.Builder().setSampleMimeType("audio/mp4a-latm").setLanguage("fr").setLabel("LV").build()),
                group(intArrayOf(C.FORMAT_HANDLED), Format.Builder().setSampleMimeType("text/vtt").setLanguage("qsm").build()),
            ),
        ).toTrackRefs()
        assertThat(refs.map { listOf(it.type, it.group, it.index) }).containsExactly(
            listOf(TrackKind.VIDEO, 0, 0),
            listOf(TrackKind.VIDEO, 0, 1),
            listOf(TrackKind.AUDIO, 1, 0),
            listOf(TrackKind.TEXT, 2, 0),
        ).inOrder()
        assertThat(refs.map { it.height }).containsExactly(720, 1080, 0, 0).inOrder()
        assertThat(refs[2].language).isEqualTo("fr")
        assertThat(refs[2].label).isEqualTo("LV")
        assertThat(refs[3].language).isEqualTo("qsm")
    }

    @Test
    fun `a track the device cannot play is never offered`() {
        val refs = Tracks(listOf(group(intArrayOf(C.FORMAT_EXCEEDS_CAPABILITIES, C.FORMAT_HANDLED), video(2160), video(1080)))).toTrackRefs()
        assertThat(refs.single().index).isEqualTo(1)
        assertThat(refs.single().height).isEqualTo(1080)
    }

    @Test
    fun `the describes-video role marks an audio description`() {
        val description = Format.Builder().setSampleMimeType("audio/mp4a-latm").setLanguage("fr").setRoleFlags(C.ROLE_FLAG_DESCRIBES_VIDEO).build()
        assertThat(Tracks(listOf(group(intArrayOf(C.FORMAT_HANDLED), description))).toTrackRefs().single().describesVideo).isTrue()
    }

    @Test
    fun `the caption and music-and-sound roles mark subtitles for the hard of hearing`() {
        fun text(role: Int) = Format.Builder().setSampleMimeType("text/vtt").setLanguage("fr").setRoleFlags(role).build()
        val refs = Tracks(
            listOf(C.ROLE_FLAG_SUBTITLE, C.ROLE_FLAG_CAPTION, C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND)
                .map { group(intArrayOf(C.FORMAT_HANDLED), text(it)) },
        ).toTrackRefs()
        assertThat(refs.map { it.hearingImpaired }).containsExactly(false, true, true).inOrder()
    }

    @Test
    fun `metadata and other tracks are left out`() {
        val id3 = Format.Builder().setSampleMimeType("application/id3").build()
        assertThat(Tracks(listOf(group(intArrayOf(C.FORMAT_HANDLED), id3))).toTrackRefs()).isEmpty()
    }

    @Test
    fun `the forced flag and the clearer-speech role are read, the latter on audio only`() {
        val refs = Tracks(
            listOf(
                Format.Builder().setSampleMimeType("text/vtt").setSelectionFlags(C.SELECTION_FLAG_FORCED or C.SELECTION_FLAG_AUTOSELECT),
                Format.Builder().setSampleMimeType("text/vtt").setSelectionFlags(C.SELECTION_FLAG_AUTOSELECT),
                Format.Builder().setSampleMimeType("audio/mp4a-latm").setRoleFlags(C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY),
                Format.Builder().setSampleMimeType("audio/mp4a-latm"),
                // LCI marks its captions with it.
                Format.Builder().setSampleMimeType("text/vtt").setRoleFlags(C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY),
            ).map { group(intArrayOf(C.FORMAT_HANDLED), it.build()) },
        ).toTrackRefs()
        assertThat(refs.map { it.forced }).containsExactly(true, false, false, false, false).inOrder()
        assertThat(refs.map { it.speechBoost }).containsExactly(false, false, true, false, false).inOrder()
    }
}

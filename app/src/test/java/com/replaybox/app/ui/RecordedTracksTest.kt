package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What each broadcaster's recorded tracks give: the Options rows, and what a Flux starts on. */
@RunWith(RobolectricTestRunner::class)
class RecordedTracksTest {

    private val robot = ComposeRobot()

    @After
    fun close() = robot.close()

    private class Selector : TrackSelector {
        val calls = mutableListOf<TrackRef?>()
        override fun select(track: TrackRef) { calls += track }
        override fun disableSubtitles() { calls += null }
        override fun capHeight(maxHeight: Int?) = Unit
    }

    private class Store(var stored: PlaybackPreferences) : PlaybackPreferenceStore {
        override fun load() = stored
        override fun save(preferences: PlaybackPreferences) { stored = preferences }
    }

    private val selector = Selector()

    /** A Flux on [refs], the track of [playing] language picked by the player. */
    private fun start(
        refs: List<TrackRef>,
        live: Boolean = false,
        roles: Boolean = live,
        playing: TrackRef = refs.first { it.type == TrackKind.AUDIO && it.language == "fr" },
        preferences: PlaybackPreferences = PlaybackPreferences(),
    ): PlayerTracks {
        selector.calls.clear()
        return PlayerTracks(selector, Store(preferences), live, roles = roles).apply { onTracks(refs, playing) }
    }

    /** Audio and Sous-titres rows as shown. */
    private fun rows(tracks: PlayerTracks): Map<String, List<String>> {
        var rows = emptyList<OptionRow>()
        robot.show { rows = optionRows(tracks, speed = null, style = SubtitleStyle(), onStyle = {}, onSpeed = {}) }
        return rows.filter { it.title == "Audio" || it.title == "Sous-titres" }.associate { row -> row.title to row.chips.map { it.label } }
    }

    private val off = PlaybackPreferences(subtitlesOn = false)

    private fun text(refs: List<TrackRef>, position: Int) = refs.filter { it.type == TrackKind.TEXT }[position]

    @Test
    fun `France TV replay is unchanged`() {
        val refs = RecordedTracks.francetv
        assertThat(rows(start(refs))).containsExactly(
            "Audio", listOf("Français", "Version originale", "Audiodescription"),
            "Sous-titres", listOf("Désactivés", "Français", "Malentendants"),
        )
        assertThat(selector.calls).containsExactly(text(refs, 0))
        start(refs, preferences = off)
        assertThat(selector.calls).containsExactly(null)
    }

    @Test
    fun `France 2 in Direct is unchanged`() {
        val refs = RecordedTracks.france2
        assertThat(rows(start(refs, live = true))).containsExactly(
            "Audio", listOf("Français", "Version originale", "Audiodescription"),
            "Sous-titres", listOf("Désactivés", "Malentendants"),
        )
        assertThat(selector.calls).containsExactly(text(refs, 0))
        start(refs, live = true, preferences = off)
        assertThat(selector.calls).containsExactly(null)
    }

    @Test
    fun `TF1 in Direct is unchanged`() {
        val refs = RecordedTracks.tf1
        assertThat(rows(start(refs, live = true))).containsExactly(
            "Audio", listOf("Français", "Version originale", "Audiodescription"),
            "Sous-titres", listOf("Désactivés", "Français", "Malentendants"),
        )
        assertThat(selector.calls).containsExactly(text(refs, 0))
        start(refs, live = true, preferences = off)
        assertThat(selector.calls).containsExactly(null)
    }

    @Test
    fun `TF1's codes keep their playlist names in replay`() {
        assertThat(rows(start(RecordedTracks.tf1)).getValue("Audio"))
            .containsExactly("Français", "Version originale", "Audiodescription").inOrder()
    }

    @Test
    fun `LCI in Direct is unchanged`() {
        val refs = RecordedTracks.lci
        assertThat(rows(start(refs, live = true)))
            .containsExactly("Sous-titres", listOf("Désactivés", "Français", "Malentendants"))
        assertThat(selector.calls).containsExactly(text(refs, 0))
        start(refs, live = true, preferences = off)
        assertThat(selector.calls).containsExactly(null)
    }

    @Test
    fun `M6 is unchanged, in Direct and in replay`() {
        val refs = RecordedTracks.m6
        assertThat(rows(start(refs, live = true))).containsExactly(
            "Audio", listOf("Français", "Version originale", "Audiodescription"),
            "Sous-titres", listOf("Désactivés", "Français", "Malentendants"),
        )
        assertThat(selector.calls).containsExactly(text(refs, 0))
        start(refs, live = true, preferences = off)
        assertThat(selector.calls).containsExactly(null)
        // Replay keeps the language alone.
        val replay = start(refs)
        assertThat(replay.subtitles.map { it.kind }).containsExactly(SubtitleKind.FRENCH)
        assertThat(selector.calls).containsExactly(text(refs, 0))
    }

    @Test
    fun `Arte in Direct names its German tracks in French`() {
        val refs = RecordedTracks.arteDirect
        assertThat(rows(start(refs, live = true))).containsExactly(
            "Audio", listOf("Français", "Version originale", "Audiodescription", "Allemand"),
            "Sous-titres", listOf("Désactivés", "Français", "Malentendants", "Allemand", "Allemand (malentendants)"),
        )
        assertThat(selector.calls).containsExactly(text(refs, 1))
    }

    @Test
    fun `an Arte film offers each full track once, never the forced ones`() {
        val refs = RecordedTracks.arteFilm
        assertThat(rows(start(refs, roles = true))).containsExactly(
            "Audio", listOf("Français", "Audiodescription", "Anglais (VO)", "Allemand"),
            "Sous-titres", listOf("Désactivés", "Français", "Allemand", "Allemand (malentendants)"),
        )
        assertThat(selector.calls).containsExactly(text(refs, 1))
    }

    @Test
    fun `an Arte documentary without a full French track takes the one for the hard of hearing`() {
        val refs = RecordedTracks.arteDocumentary
        assertThat(rows(start(refs, roles = true))).containsExactly(
            "Audio", listOf("Français", "Allemand"),
            "Sous-titres", listOf("Désactivés", "Malentendants", "Allemand (malentendants)"),
        )
        assertThat(selector.calls).containsExactly(text(refs, 1))
    }

    @Test
    fun `subtitles off on Arte, the forced track follows the audio`() {
        val refs = RecordedTracks.arteFilm
        val tracks = start(refs, roles = true, preferences = off)
        assertThat(selector.calls).containsExactly(text(refs, 0))
        assertThat(tracks.subtitlesOn).isFalse()
        selector.calls.clear()
        for (audio in tracks.audios.filter { it.kind == AudioKind.OTHER }) tracks.chooseAudio(audio)
        // English, then German: each with its own forced track.
        assertThat(selector.calls.map { it?.type to it?.language }).containsExactly(
            TrackKind.AUDIO to "en", TrackKind.TEXT to "en", TrackKind.AUDIO to "de", TrackKind.TEXT to "de",
        ).inOrder()
        assertThat(selector.calls.filter { it?.type == TrackKind.TEXT }.all { it!!.forced }).isTrue()
    }

    @Test
    fun `Arte's clearer speech never plays by itself`() {
        val refs = RecordedTracks.arteDocumentary
        val boosted = refs.first { it.type == TrackKind.AUDIO && it.speechBoost && it.language == "fr" }
        start(refs, roles = true, playing = boosted)
        assertThat(selector.calls.first()).isEqualTo(refs.first { it.type == TrackKind.AUDIO })
    }

    /** The checked chip of the Audio and Sous-titres rows. */
    private fun checked(tracks: PlayerTracks): List<List<String>> {
        var rows = emptyList<OptionRow>()
        robot.show { rows = optionRows(tracks, speed = null, style = SubtitleStyle(), onStyle = {}, onSpeed = {}) }
        return rows.filter { it.title == "Audio" || it.title == "Sous-titres" }.map { row -> row.chips.filter { it.selected }.map { it.label } }
    }

    private fun PlayerTracks.chooseGerman(): PlayerTracks = apply {
        chooseAudio(audios.single { it.track.language == "de" })
        chooseSubtitle(subtitles.last())
    }

    @Test
    fun `in replay the chosen German tracks carry the check, and only they`() {
        assertThat(checked(start(RecordedTracks.arteFilm, roles = true).chooseGerman()))
            .containsExactly(listOf("Allemand"), listOf("Allemand (malentendants)")).inOrder()
    }

    @Test
    fun `in Direct the chosen German tracks carry the check, and only they`() {
        val tracks = start(RecordedTracks.arteDirect, live = true)
        tracks.chooseAudio(tracks.audios.single { it.track.language == "de" })
        tracks.chooseSubtitle(tracks.subtitles.single { it.track.language == "qgs" })
        assertThat(checked(tracks)).containsExactly(listOf("Allemand"), listOf("Allemand (malentendants)")).inOrder()
    }

    @Test
    fun `with German subtitles only, Desactives carries the check`() {
        val german = RecordedTracks.arteFilm.filter { it.type != TrackKind.TEXT || it.language == "de" }
        assertThat(checked(start(german, roles = true))).containsExactly(listOf("Français"), listOf("Désactivés")).inOrder()
    }
}

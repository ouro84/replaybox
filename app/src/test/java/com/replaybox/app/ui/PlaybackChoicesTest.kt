package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Options panel choices from the tracks the player has (decisions Q5-Q8, Q10). */
class PlaybackChoicesTest {

    private fun audio(group: Int, language: String?, describesVideo: Boolean = false) =
        TrackRef(TrackKind.AUDIO, group, 0, language, label = null, describesVideo = describesVideo)

    @Test
    fun `a language named by the playlist starts with a capital, like the others`() {
        val german = TrackRef(TrackKind.TEXT, 0, 0, "de", label = "allemand")
        assertThat(otherName(german)).isEqualTo("Allemand")
        assertThat(otherName(german.copy(label = null))).isEqualTo("Allemand")
        // The language is known: its name comes first, the label only when it is not.
        assertThat(otherName(german.copy(label = "VO"))).isEqualTo("Allemand")
        assertThat(otherName(german.copy(language = null))).isEqualTo("allemand")
    }

    private fun text(group: Int, language: String?) = TrackRef(TrackKind.TEXT, group, 0, language, label = null)

    private fun video(group: Int, index: Int, height: Int) = TrackRef(TrackKind.VIDEO, group, index, null, null, height = height)

    // Measured France TV set (VO + AD): fr main, qaa alternate, qad description.
    private val ftvAudio = listOf(audio(1, "fr"), audio(2, "qaa"), audio(3, "qad", describesVideo = true))

    @Test
    fun `audio choices follow Français, Version originale, Audiodescription`() {
        assertThat(PlaybackChoices.audio(ftvAudio.reversed()).map { it.kind })
            .containsExactly(AudioKind.FRENCH, AudioKind.ORIGINAL, AudioKind.DESCRIPTION).inOrder()
    }

    @Test
    fun `audio description is recognised by language or by role`() {
        assertThat(PlaybackChoices.audio(listOf(audio(1, "qad"))).single().kind).isEqualTo(AudioKind.DESCRIPTION)
        assertThat(PlaybackChoices.audio(listOf(audio(1, "fr", describesVideo = true))).single().kind).isEqualTo(AudioKind.DESCRIPTION)
    }

    @Test
    fun `one choice per audio kind, the first group wins`() {
        val choices = PlaybackChoices.audio(listOf(audio(1, "fr"), audio(4, "fra")))
        assertThat(choices).hasSize(1)
        assertThat(choices.single().track.group).isEqualTo(1)
    }

    @Test
    fun `unknown audio languages stay distinct`() {
        assertThat(PlaybackChoices.audio(listOf(audio(1, "en"), audio(2, "de"))).map { it.kind })
            .containsExactly(AudioKind.OTHER, AudioKind.OTHER)
    }

    @Test
    fun `default audio is the remembered kind when present, Français otherwise`() {
        val full = PlaybackChoices.audio(ftvAudio)
        assertThat(PlaybackChoices.defaultAudio(full, AudioKind.DESCRIPTION)?.kind).isEqualTo(AudioKind.DESCRIPTION)
        assertThat(PlaybackChoices.defaultAudio(full, null)?.kind).isEqualTo(AudioKind.FRENCH)
        val frOnly = PlaybackChoices.audio(listOf(audio(1, "fr")))
        assertThat(PlaybackChoices.defaultAudio(frOnly, AudioKind.ORIGINAL)?.kind).isEqualTo(AudioKind.FRENCH)
        assertThat(PlaybackChoices.defaultAudio(emptyList(), AudioKind.ORIGINAL)).isNull()
    }

    @Test
    fun `no override when the playing track is already the wanted kind, even outside the deduped list`() {
        val tracks = listOf(audio(1, "fr"), audio(4, "fr"), audio(2, "qaa"))
        val choices = PlaybackChoices.audio(tracks)
        // Media3 picked fr group 4 (e.g. 5.1): keep it, do not force group 1.
        assertThat(PlaybackChoices.audioToApply(choices, null, playing = tracks[1])).isNull()
        assertThat(PlaybackChoices.audioToApply(choices, AudioKind.ORIGINAL, playing = tracks[1])?.track?.group).isEqualTo(2)
        assertThat(PlaybackChoices.audioToApply(choices, null, playing = null)?.kind).isEqualTo(AudioKind.FRENCH)
        assertThat(PlaybackChoices.kindOf(tracks[1])).isEqualTo(AudioKind.FRENCH)
    }

    @Test
    fun `subtitles dedupe the side-loaded French track against the manifest one`() {
        val choices = PlaybackChoices.subtitles(listOf(text(5, "fr"), text(6, "qsm"), text(9, "fra")))
        assertThat(choices.map { it.kind }).containsExactly(SubtitleKind.FRENCH, SubtitleKind.HEARING_IMPAIRED).inOrder()
        assertThat(choices.first().track.group).isEqualTo(5)
    }

    @Test
    fun `default subtitles - French first, then hearing impaired, then the first track`() {
        assertThat(PlaybackChoices.defaultSubtitle(PlaybackChoices.subtitles(listOf(text(6, "qsm"), text(5, "fr"))))?.kind)
            .isEqualTo(SubtitleKind.FRENCH)
        assertThat(PlaybackChoices.defaultSubtitle(PlaybackChoices.subtitles(listOf(text(6, "qsm"))))?.kind)
            .isEqualTo(SubtitleKind.HEARING_IMPAIRED)
        assertThat(PlaybackChoices.defaultSubtitle(PlaybackChoices.subtitles(listOf(text(7, "de"))))?.kind)
            .isEqualTo(SubtitleKind.OTHER)
        assertThat(PlaybackChoices.defaultSubtitle(emptyList())).isNull()
    }

    private fun subtitles(vararg languages: String) =
        PlaybackChoices.subtitles(languages.mapIndexed { i, language -> text(i, language) })

    @Test
    fun `subtitles off apply nothing`() {
        assertThat(PlaybackChoices.subtitleToApply(subtitles("fr", "qsm"), on = false, SubtitleKind.FRENCH)).isNull()
    }

    @Test
    fun `the stored kind applies when the Flux has it`() {
        assertThat(PlaybackChoices.subtitleToApply(subtitles("fr", "qsm"), on = true, SubtitleKind.HEARING_IMPAIRED)?.kind)
            .isEqualTo(SubtitleKind.HEARING_IMPAIRED)
    }

    @Test
    fun `stored kind missing falls back without losing it`() {
        assertThat(PlaybackChoices.subtitleToApply(subtitles("fr"), on = true, SubtitleKind.HEARING_IMPAIRED)?.kind)
            .isEqualTo(SubtitleKind.FRENCH)
    }

    @Test
    fun `a known foreign language is never picked by itself, an unknown one still is`() {
        for (language in listOf("de", "qgs", "en-gb")) {
            assertThat(PlaybackChoices.subtitleToApply(subtitles(language), on = true, SubtitleKind.FRENCH)).isNull()
        }
        assertThat(PlaybackChoices.subtitleToApply(subtitles("de", "qfr"), on = true, SubtitleKind.FRENCH)?.track?.language).isEqualTo("qfr")
        assertThat(PlaybackChoices.subtitleToApply(subtitles("und"), on = true, SubtitleKind.FRENCH)?.track?.language).isEqualTo("und")
    }

    @Test
    fun `no track, no choice`() {
        assertThat(PlaybackChoices.subtitleToApply(emptyList(), on = true, SubtitleKind.FRENCH)).isNull()
    }

    @Test
    fun `qualities are the distinct heights from 576 up, highest first`() {
        val ladder = listOf(1080, 1080, 900, 720, 576, 432).mapIndexed { i, h -> video(0, i, h) }
        assertThat(PlaybackChoices.qualities(ladder)).containsExactly(1080, 900, 720, 576).inOrder()
        assertThat(PlaybackChoices.qualities(listOf(video(0, 0, 432)))).isEmpty()
    }

    @Test
    fun `the selected quality is the largest step under the cap`() {
        assertThat(PlaybackChoices.selectedQuality(listOf(1080, 720, 576), null)).isNull()
        assertThat(PlaybackChoices.selectedQuality(listOf(1080, 720, 576), 900)).isEqualTo(720)
        assertThat(PlaybackChoices.selectedQuality(listOf(1080, 720), 480)).isEqualTo(720)
        assertThat(PlaybackChoices.selectedQuality(emptyList(), 720)).isNull()
    }

    @Test
    fun `speeds are 0,75 to 1,5`() {
        assertThat(PlaybackChoices.SPEEDS).containsExactly(0.75f, 1f, 1.25f, 1.5f).inOrder()
        assertThat(PlaybackChoices.SPEEDS.map(PlaybackChoices::speedLabel))
            .containsExactly("0,75×", "1×", "1,25×", "1,5×").inOrder()
    }

    private fun liveText(group: Int, language: String, hearingImpaired: Boolean = false) =
        TrackRef(TrackKind.TEXT, group, 0, language, null, hearingImpaired = hearingImpaired)

    private fun kinds(roles: Boolean, vararg tracks: TrackRef) =
        PlaybackChoices.subtitles(tracks.toList(), roles).map { it.kind to it.track.group }

    @Test
    fun `in Direct TF1's mul and qfr are the original version and the audio description`() {
        val tracks = listOf(audio(1, "qfr"), audio(2, "mul"), audio(3, "fr"))
        assertThat(PlaybackChoices.audio(tracks, roles = true).map { it.kind to it.track.group })
            .containsExactly(AudioKind.FRENCH to 3, AudioKind.ORIGINAL to 2, AudioKind.DESCRIPTION to 1).inOrder()
        assertThat(PlaybackChoices.kindOf(tracks[1], roles = true)).isEqualTo(AudioKind.ORIGINAL)
        // Replay is unchanged.
        assertThat(PlaybackChoices.audio(tracks).map { it.kind })
            .containsExactly(AudioKind.FRENCH, AudioKind.OTHER, AudioKind.OTHER).inOrder()
        assertThat(PlaybackChoices.kindOf(tracks[0])).isEqualTo(AudioKind.OTHER)
    }

    @Test
    fun `in Direct the role tells the two French tracks of M6 apart`() {
        val tracks = arrayOf(liveText(3, "fr", hearingImpaired = true), liveText(4, "fr"))
        assertThat(kinds(roles = true, *tracks))
            .containsExactly(SubtitleKind.FRENCH to 4, SubtitleKind.HEARING_IMPAIRED to 3).inOrder()
        // Replay is unchanged: the first French track, whatever its role.
        assertThat(kinds(roles = false, *tracks)).containsExactly(SubtitleKind.FRENCH to 3)
    }

    @Test
    fun `in Direct qsm and qfr are for the hard of hearing, other languages stay others`() {
        assertThat(kinds(roles = true, liveText(1, "qsm"))).containsExactly(SubtitleKind.HEARING_IMPAIRED to 1)
        assertThat(kinds(roles = true, liveText(1, "qfr"))).containsExactly(SubtitleKind.HEARING_IMPAIRED to 1)
        assertThat(kinds(roles = false, liveText(1, "qfr"))).containsExactly(SubtitleKind.OTHER to 1)
        // Arte: de, fr, qgs, qsm.
        assertThat(kinds(roles = true, liveText(1, "de"), liveText(2, "fr"), liveText(3, "qgs", hearingImpaired = true), liveText(4, "qsm")))
            .containsExactly(
                SubtitleKind.FRENCH to 2, SubtitleKind.HEARING_IMPAIRED to 4, SubtitleKind.OTHER to 1, SubtitleKind.OTHER to 3,
            ).inOrder()
    }

    @Test
    fun `forced subtitles and clearer speech are never offered, whoever broadcasts them`() {
        val tracks = listOf(audio(1, "fr").copy(speechBoost = true), audio(2, "fr"), text(3, "fr").copy(forced = true), text(4, "de"))
        for (roles in listOf(false, true)) {
            assertThat(PlaybackChoices.audio(tracks, roles).map { it.track.group }).containsExactly(2)
            assertThat(PlaybackChoices.subtitles(tracks, roles).map { it.track.group }).containsExactly(4)
        }
    }

    @Test
    fun `the forced track is the one of the audio's language`() {
        val tracks = listOf(text(1, "de").copy(forced = true), text(2, "fr"), text(3, "fr").copy(forced = true))
        assertThat(PlaybackChoices.forcedSubtitle(tracks, "fra")?.group).isEqualTo(3)
        assertThat(PlaybackChoices.forcedSubtitle(tracks, "de")?.group).isEqualTo(1)
        assertThat(PlaybackChoices.forcedSubtitle(tracks, "qaa")).isNull()
        assertThat(PlaybackChoices.forcedSubtitle(tracks, null)).isNull()
        assertThat(PlaybackChoices.forcedSubtitle(listOf(text(1, null).copy(forced = true)), null)).isNull()
    }

    @Test
    fun `where the roles count, a German audio description is not the French one`() {
        val tracks = listOf(audio(1, "de", describesVideo = true), audio(2, "fr"), audio(3, "de"))
        assertThat(PlaybackChoices.audio(tracks, roles = true).map { it.kind to it.track.group })
            .containsExactly(AudioKind.FRENCH to 2, AudioKind.OTHER to 1, AudioKind.OTHER to 3).inOrder()
        // Elsewhere the role alone decides, as before.
        assertThat(PlaybackChoices.audio(tracks).map { it.kind })
            .containsExactly(AudioKind.FRENCH, AudioKind.DESCRIPTION, AudioKind.OTHER).inOrder()
    }

    @Test
    fun `clearer speech is dropped only next to the plain track of its language and kind`() {
        val german = audio(1, "de")
        val boosted = audio(2, "fr").copy(speechBoost = true)
        val description = audio(3, "fr", describesVideo = true)
        for (roles in listOf(false, true)) {
            assertThat(PlaybackChoices.audio(listOf(german, boosted, description), roles).map { it.kind to it.track.group })
                .containsExactly(AudioKind.FRENCH to 2, AudioKind.DESCRIPTION to 3, AudioKind.OTHER to 1).inOrder()
            assertThat(PlaybackChoices.audio(listOf(german, boosted, description, audio(4, "fra")), roles).map { it.track.group })
                .containsExactly(4, 3, 1).inOrder()
        }
    }
}

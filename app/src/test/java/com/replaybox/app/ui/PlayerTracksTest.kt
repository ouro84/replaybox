package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannelId
import org.junit.Test

/** What a Flux starts on, and what the viewer's choices in Options leave behind. */
class PlayerTracksTest {

    private class FakeSelector : TrackSelector {
        val calls = mutableListOf<String>()
        override fun select(track: TrackRef) { calls += "select ${track.type} ${track.group}" }
        override fun disableSubtitles() { calls += "subtitles off" }
        override fun capHeight(maxHeight: Int?) { calls += "cap $maxHeight" }
    }

    private class FakeStore(var stored: PlaybackPreferences = PlaybackPreferences()) : PlaybackPreferenceStore {
        var saves = 0
        override fun load() = stored
        override fun save(preferences: PlaybackPreferences) {
            saves++
            stored = preferences
        }
    }

    private fun audio(group: Int, language: String) = TrackRef(TrackKind.AUDIO, group, 0, language, null)
    private fun text(group: Int, language: String) = TrackRef(TrackKind.TEXT, group, 0, language, null)

    private val selector = FakeSelector()
    private val full = listOf(audio(1, "fr"), audio(2, "qaa"), text(3, "fr"), text(4, "qsm"))

    @Test
    fun `a Flux starts on the remembered choices and writes nothing`() {
        val store = FakeStore(PlaybackPreferences(audio = AudioKind.ORIGINAL, subtitleKind = SubtitleKind.HEARING_IMPAIRED))
        val tracks = PlayerTracks(selector, store)
        tracks.onTracks(full, playingAudio = full[0])
        assertThat(selector.calls).containsExactly("select AUDIO 2", "select TEXT 4").inOrder()
        assertThat(tracks.audioKind).isEqualTo(AudioKind.ORIGINAL)
        assertThat(tracks.subtitleKind).isEqualTo(SubtitleKind.HEARING_IMPAIRED)
        assertThat(store.saves).isEqualTo(0)
    }

    @Test
    fun `audio already right is not forced`() {
        val tracks = PlayerTracks(selector, FakeStore())
        tracks.onTracks(listOf(audio(1, "fr")), playingAudio = audio(1, "fr"))
        assertThat(selector.calls).isEmpty()
        assertThat(tracks.audioKind).isEqualTo(AudioKind.FRENCH)
    }

    @Test
    fun `the choices apply once, not on every change of tracks`() {
        val tracks = PlayerTracks(selector, FakeStore())
        tracks.onTracks(full, playingAudio = full[0])
        tracks.chooseSubtitle(null)
        selector.calls.clear()
        tracks.onTracks(full, playingAudio = full[0])
        assertThat(selector.calls).isEmpty()
        assertThat(tracks.subtitlesOn).isFalse()
    }

    @Test
    fun `a fallback kind is applied, not remembered`() {
        val store = FakeStore()
        val tracks = PlayerTracks(selector, store)
        tracks.onTracks(listOf(text(4, "qsm")), playingAudio = null)
        assertThat(tracks.subtitleKind).isEqualTo(SubtitleKind.HEARING_IMPAIRED)
        assertThat(store.stored.subtitleKind).isEqualTo(SubtitleKind.FRENCH)
        assertThat(store.saves).isEqualTo(0)
    }

    @Test
    fun `subtitles stored off stay off`() {
        val tracks = PlayerTracks(selector, FakeStore(PlaybackPreferences(subtitlesOn = false)))
        assertThat(tracks.subtitlesOn).isFalse()
        tracks.onTracks(full, playingAudio = full[0])
        assertThat(selector.calls).containsExactly("subtitles off")
        assertThat(tracks.subtitlesOn).isFalse()
    }

    @Test
    fun `the viewer's choices are remembered`() {
        val store = FakeStore()
        val tracks = PlayerTracks(selector, store)
        tracks.onTracks(full, playingAudio = full[0])
        tracks.chooseAudio(PlaybackChoices.audio(full)[1])
        tracks.chooseSubtitle(PlaybackChoices.subtitles(full)[1])
        tracks.chooseQuality(720)
        assertThat(store.stored)
            .isEqualTo(PlaybackPreferences(audio = AudioKind.ORIGINAL, maxHeight = 720, subtitleKind = SubtitleKind.HEARING_IMPAIRED))
        assertThat(selector.calls.last()).isEqualTo("cap 720")
    }

    @Test
    fun `the toggle comes back to the kind it left`() {
        val store = FakeStore(PlaybackPreferences(subtitleKind = SubtitleKind.HEARING_IMPAIRED))
        val tracks = PlayerTracks(selector, store)
        tracks.onTracks(full, playingAudio = full[0])
        tracks.toggleSubtitles()
        assertThat(tracks.subtitlesOn).isFalse()
        assertThat(store.stored.subtitlesOn).isFalse()
        tracks.toggleSubtitles()
        assertThat(tracks.subtitleKind).isEqualTo(SubtitleKind.HEARING_IMPAIRED)
        assertThat(store.stored.subtitlesOn).isTrue()
    }

    private fun caption(group: Int) = text(group, "fr").copy(hearingImpaired = true)

    @Test
    fun `in Direct the toggle never remembers a kind the viewer did not choose`() {
        val store = FakeStore()
        val tracks = PlayerTracks(selector, store, live = true)
        // France TV in Direct: one track, for the hard of hearing.
        tracks.onTracks(listOf(caption(3)), playingAudio = null)
        assertThat(tracks.subtitleKind).isEqualTo(SubtitleKind.HEARING_IMPAIRED)
        tracks.toggleSubtitles()
        tracks.toggleSubtitles()
        assertThat(tracks.subtitlesOn).isTrue()
        assertThat(store.stored).isEqualTo(PlaybackPreferences())
        // Chosen in Options, it is remembered as in replay.
        tracks.chooseSubtitle(tracks.subtitles.single())
        assertThat(store.stored.subtitleKind).isEqualTo(SubtitleKind.HEARING_IMPAIRED)
    }

    @Test
    fun `in Direct a remembered original version finds TF1's`() {
        val store = FakeStore(PlaybackPreferences(audio = AudioKind.ORIGINAL))
        val tracks = PlayerTracks(selector, store, live = true)
        val tf1 = listOf(audio(1, "fr"), audio(2, "mul"), audio(3, "qfr"))
        tracks.onTracks(tf1, playingAudio = tf1[0])
        assertThat(selector.calls).containsExactly("select AUDIO 2")
        assertThat(tracks.audioKind).isEqualTo(AudioKind.ORIGINAL)
        // Already playing: nothing to force.
        selector.calls.clear()
        PlayerTracks(selector, store, live = true).onTracks(tf1, playingAudio = tf1[1])
        assertThat(selector.calls).isEmpty()
    }

    @Test
    fun `in Direct the choices follow the tracks of a new period, unwritten`() {
        val store = FakeStore()
        val tracks = PlayerTracks(selector, store, live = true)
        tracks.onTracks(full, playingAudio = full[0])
        tracks.chooseAudio(PlaybackChoices.audio(full)[1])
        tracks.chooseSubtitle(null)
        val saves = store.saves
        selector.calls.clear()
        tracks.onTracks(full, playingAudio = full[1])
        assertThat(selector.calls).isEmpty()
        val period = listOf(audio(5, "fr"), audio(6, "qaa"), text(7, "fr"))
        tracks.onTracks(period, playingAudio = period[0])
        assertThat(selector.calls).containsExactly("select AUDIO 6", "subtitles off").inOrder()
        assertThat(store.saves).isEqualTo(saves)
    }

    @Test
    fun `in Direct a fallback never outranks the Profile's choice once its track arrives`() {
        val store = FakeStore(PlaybackPreferences(audio = AudioKind.ORIGINAL, subtitleKind = SubtitleKind.HEARING_IMPAIRED))
        val tracks = PlayerTracks(selector, store, live = true)
        val dubbed = listOf(audio(1, "fr"), text(2, "fr"))
        tracks.onTracks(dubbed, playingAudio = dubbed[0])
        assertThat(tracks.audioKind).isEqualTo(AudioKind.FRENCH)
        selector.calls.clear()
        tracks.onTracks(full, playingAudio = full[0])
        assertThat(selector.calls).containsExactly("select AUDIO 2", "select TEXT 4").inOrder()
        assertThat(store.saves).isEqualTo(0)
    }

    @Test
    fun `a language chosen once survives a silent recovery, not a zap`() {
        val oneOffs = LiveOneOffs()
        val store = FakeStore()
        val arte = LiveChannelId("arte")
        val tracks = listOf(audio(1, "fr"), audio(2, "de"), text(3, "fr"), text(4, "de"))
        fun flux(channel: LiveChannelId) = PlayerTracks(selector, store, live = true, oneOff = oneOffs.of(channel))
            .apply { onTracks(tracks, playingAudio = tracks[0]) }
        val first = flux(arte)
        first.chooseAudio(PlaybackChoices.audio(tracks).first { it.kind == AudioKind.OTHER })
        first.chooseSubtitle(first.subtitles.first { it.kind == SubtitleKind.OTHER })
        selector.calls.clear()
        flux(arte)
        assertThat(selector.calls).containsExactly("select AUDIO 2", "select TEXT 4").inOrder()
        selector.calls.clear()
        flux(LiveChannelId("france-2"))
        flux(arte)
        assertThat(selector.calls).containsExactly("select TEXT 3", "select TEXT 3")
    }

    @Test
    fun `Arte's Direct starts in German, the Profile's French is asked for explicitly`() {
        val tracks = PlayerTracks(selector, FakeStore(), live = true)
        val arte = listOf(
            audio(1, "de"), audio(2, "fr"), audio(3, "qaa"), audio(4, "qad"),
            text(5, "de"), text(6, "fr"), text(7, "qgs"), text(8, "qsm"),
        )
        tracks.onTracks(arte, playingAudio = arte[0])
        assertThat(selector.calls).containsExactly("select AUDIO 2", "select TEXT 6").inOrder()
        assertThat(tracks.audioKind).isEqualTo(AudioKind.FRENCH)
    }

    @Test
    fun `no text track, no subtitles button`() {
        val tracks = PlayerTracks(selector, FakeStore())
        tracks.onTracks(listOf(audio(1, "fr")), playingAudio = audio(1, "fr"))
        assertThat(tracks.hasText).isFalse()
    }

    private fun forced(group: Int, language: String) = text(group, language).copy(forced = true)

    @Test
    fun `a Flux with forced subtitles alone shows them and offers nothing`() {
        for (on in listOf(true, false)) {
            selector.calls.clear()
            val store = FakeStore(PlaybackPreferences(subtitlesOn = on))
            val tracks = PlayerTracks(selector, store)
            tracks.onTracks(listOf(audio(1, "fr"), forced(2, "de"), forced(3, "fr")), playingAudio = audio(1, "fr"))
            assertThat(selector.calls).containsExactly("select TEXT 3")
            assertThat(tracks.hasText).isFalse()
            assertThat(tracks.subtitlesOn).isEqualTo(on)
            assertThat(store.saves).isEqualTo(0)
        }
    }

    @Test
    fun `turning subtitles off leaves the forced ones, or none in another language`() {
        val tracks = PlayerTracks(selector, FakeStore())
        val refs = listOf(audio(1, "fr"), audio(2, "en"), text(3, "fr"), forced(4, "fr"))
        tracks.onTracks(refs, playingAudio = refs[0])
        tracks.toggleSubtitles()
        assertThat(selector.calls).containsExactly("select TEXT 3", "select TEXT 4").inOrder()
        assertThat(tracks.subtitlesOn).isFalse()
        selector.calls.clear()
        tracks.chooseAudio(tracks.audios.last())
        assertThat(selector.calls).containsExactly("select AUDIO 2", "subtitles off").inOrder()
    }

    @Test
    fun `with subtitles on, another audio leaves them alone`() {
        val tracks = PlayerTracks(selector, FakeStore())
        val refs = listOf(audio(1, "fr"), audio(2, "en"), text(3, "fr"), forced(4, "en"))
        tracks.onTracks(refs, playingAudio = refs[0])
        selector.calls.clear()
        tracks.chooseAudio(tracks.audios.last())
        assertThat(selector.calls).containsExactly("select AUDIO 2")
    }

    @Test
    fun `the toggle comes back to the very track it left`() {
        val tracks = PlayerTracks(selector, FakeStore(), roles = true)
        val refs = listOf(text(1, "fr"), text(2, "de"), text(3, "de").copy(hearingImpaired = true))
        tracks.onTracks(refs, playingAudio = null)
        tracks.chooseSubtitle(tracks.subtitles.last())
        tracks.toggleSubtitles()
        tracks.toggleSubtitles()
        assertThat(selector.calls.last()).isEqualTo("select TEXT 3")
    }

    @Test
    fun `with foreign subtitles only, the button starts off and one press shows them`() {
        for (live in listOf(false, true)) {
            selector.calls.clear()
            val store = FakeStore()
            val tracks = PlayerTracks(selector, store, live = live)
            val refs = listOf(audio(1, "fr"), text(2, "de"), text(3, "en"), forced(4, "fr"))
            tracks.onTracks(refs, playingAudio = refs[0])
            assertThat(selector.calls).containsExactly("select TEXT 4")
            assertThat(tracks.hasText).isTrue()
            assertThat(tracks.subtitlesOn).isFalse()
            // The Profile still wants subtitles: the next Épisode in French has them.
            assertThat(store.saves).isEqualTo(0)
            tracks.toggleSubtitles()
            assertThat(selector.calls.last()).isEqualTo("select TEXT 2")
            assertThat(tracks.subtitlesOn).isTrue()
            tracks.toggleSubtitles()
            assertThat(selector.calls.last()).isEqualTo("select TEXT 4")
            assertThat(tracks.subtitlesOn).isFalse()
            // Showing and hiding them says nothing of French ones.
            assertThat(store.saves).isEqualTo(0)
        }
    }

    @Test
    fun `in Direct foreign subtitles turned on last through a recovery, until French ones come`() {
        val oneOffs = LiveOneOffs()
        val store = FakeStore()
        fun flux(vararg refs: TrackRef) = PlayerTracks(selector, store, live = true, oneOff = oneOffs.of(LiveChannelId("arte")))
            .apply { onTracks(refs.toList(), playingAudio = null) }
        flux(text(1, "de")).toggleSubtitles()
        selector.calls.clear()
        val recovered = flux(text(1, "de"))
        assertThat(selector.calls).containsExactly("select TEXT 1")
        selector.calls.clear()
        recovered.onTracks(listOf(text(1, "de"), text(2, "fr")), playingAudio = null)
        assertThat(selector.calls).containsExactly("select TEXT 2")
    }

    @Test
    fun `in Direct a one-off audio description comes back after a recovery, not the plain track of its language`() {
        val oneOffs = LiveOneOffs()
        val refs = listOf(audio(1, "fr"), audio(2, "de"), audio(3, "de").copy(describesVideo = true))
        fun flux(playing: TrackRef) = PlayerTracks(selector, FakeStore(), live = true, oneOff = oneOffs.of(LiveChannelId("arte")))
            .apply { onTracks(refs, playingAudio = playing) }
        val first = flux(refs[0])
        first.chooseAudio(first.audios.single { it.track.describesVideo })
        selector.calls.clear()
        flux(refs[1])
        assertThat(selector.calls).containsExactly("select AUDIO 3")
        // Already playing: nothing to force.
        selector.calls.clear()
        flux(refs[2])
        assertThat(selector.calls).isEmpty()
    }

    @Test
    fun `in Arte's replay the toggle never remembers a kind the viewer did not choose`() {
        val store = FakeStore()
        val tracks = PlayerTracks(selector, store, roles = true)
        // A documentary: its one French track is for the hard of hearing.
        tracks.onTracks(listOf(caption(3)), playingAudio = null)
        tracks.toggleSubtitles()
        assertThat(store.stored).isEqualTo(PlaybackPreferences(subtitlesOn = false))
        tracks.toggleSubtitles()
        assertThat(tracks.subtitleKind).isEqualTo(SubtitleKind.HEARING_IMPAIRED)
        assertThat(store.stored).isEqualTo(PlaybackPreferences())
        // Chosen in Options, it is remembered.
        tracks.chooseSubtitle(tracks.subtitles.single())
        assertThat(store.stored.subtitleKind).isEqualTo(SubtitleKind.HEARING_IMPAIRED)
    }

    @Test
    fun `foreign subtitles shown by the button leave subtitles off for a Profile that wants none`() {
        val oneOffs = LiveOneOffs()
        val store = FakeStore(PlaybackPreferences(subtitlesOn = false))
        fun flux() = PlayerTracks(selector, store, live = true, oneOff = oneOffs.of(LiveChannelId("arte")))
            .apply { onTracks(listOf(text(1, "de")), playingAudio = null) }
        flux().toggleSubtitles()
        selector.calls.clear()
        // A silent recovery keeps them.
        val recovered = flux()
        assertThat(selector.calls).containsExactly("select TEXT 1")
        recovered.toggleSubtitles()
        assertThat(recovered.subtitlesOn).isFalse()
        assertThat(store.saves).isEqualTo(0)
    }

    @Test
    fun `a foreign language chosen in Options, then hidden, is remembered as off`() {
        val store = FakeStore()
        val tracks = PlayerTracks(selector, store, roles = true)
        tracks.onTracks(listOf(text(1, "de")), playingAudio = null)
        tracks.chooseSubtitle(tracks.subtitles.single())
        tracks.toggleSubtitles()
        assertThat(store.stored.subtitlesOn).isFalse()
    }

    @Test
    fun `another language chosen where the roles count keeps the remembered original version`() {
        val refs = listOf(audio(1, "fr"), audio(2, "en"))
        fun remembered(roles: Boolean): AudioKind? {
            val store = FakeStore(PlaybackPreferences(audio = AudioKind.ORIGINAL))
            val tracks = PlayerTracks(selector, store, roles = roles)
            tracks.onTracks(refs, playingAudio = refs[0])
            tracks.chooseAudio(tracks.audios.last())
            return store.stored.audio
        }
        assertThat(remembered(roles = true)).isEqualTo(AudioKind.ORIGINAL)
        // The other replays are unchanged.
        assertThat(remembered(roles = false)).isNull()
    }

    @Test
    fun `a clearer-speech track that is the only French audio plays, and is not forced twice`() {
        val refs = listOf(audio(1, "de"), audio(2, "fr").copy(speechBoost = true))
        val tracks = PlayerTracks(selector, FakeStore(), roles = true)
        tracks.onTracks(refs, playingAudio = refs[0])
        assertThat(selector.calls).containsExactly("select AUDIO 2")
        selector.calls.clear()
        PlayerTracks(selector, FakeStore(), roles = true).onTracks(refs, playingAudio = refs[1])
        assertThat(selector.calls).isEmpty()
    }

    @Test
    fun `in Direct French subtitles turned on after a recovery outlast the German ones chosen before`() {
        val oneOffs = LiveOneOffs()
        val store = FakeStore()
        val refs = listOf(text(1, "fr"), text(2, "de"))
        fun flux() = PlayerTracks(selector, store, live = true, oneOff = oneOffs.of(LiveChannelId("arte")))
            .apply { onTracks(refs, playingAudio = null) }
        val first = flux()
        first.chooseSubtitle(first.subtitles.last())
        first.toggleSubtitles()
        val recovered = flux()
        recovered.toggleSubtitles()
        assertThat(selector.calls.last()).isEqualTo("select TEXT 1")
        recovered.onTracks(refs + text(3, "en"), playingAudio = null)
        assertThat(selector.calls.last()).isEqualTo("select TEXT 1")
    }
}

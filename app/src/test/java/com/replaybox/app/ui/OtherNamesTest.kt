package com.replaybox.app.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Names of the tracks that are neither French nor a kind of their own. */
@RunWith(RobolectricTestRunner::class)
class OtherNamesTest {

    private fun track(group: Int, language: String?, label: String? = null) = TrackRef(TrackKind.AUDIO, group, 0, language, label)

    private fun names(vararg tracks: TrackRef): List<String> {
        val names = otherNames(tracks.toList(), ApplicationProvider.getApplicationContext<Context>().resources)
        return tracks.map(names::getValue)
    }

    @Test
    fun `a known language has its French name, whatever the playlist calls it`() {
        assertThat(names(track(1, "de", "German"), track(2, "en"), track(3, "pt-br", "Portuguese")))
            .containsExactly("Allemand", "Anglais", "Portugais").inOrder()
    }

    @Test
    fun `an unknown language keeps the playlist's label`() {
        assertThat(names(track(1, "qfr", "Audiodescription"), track(2, "mul", "Version originale"), track(3, "und", "Commentaires"), track(4, null, "Piste 4")))
            .containsExactly("Audiodescription", "Version originale", "Commentaires", "Piste 4").inOrder()
        assertThat(names(track(1, null))).containsExactly("?")
    }

    @Test
    fun `what sets a track apart follows in brackets`() {
        assertThat(
            names(
                track(1, "de", "German").copy(hearingImpaired = true),
                track(2, "qgs", "ALL SME"),
                track(3, "de").copy(describesVideo = true),
                track(4, "en", "anglais (VO)"),
                track(5, "it", "Italian (Dolby)"),
            ),
        ).containsExactly(
            "Allemand (malentendants)", "Allemand (malentendants) 2", "Allemand (audiodescription)", "Anglais (VO)", "Italien",
        ).inOrder()
    }

    @Test
    fun `two tracks never read the same`() {
        assertThat(names(track(1, "pt"), track(2, "pt-br"), track(3, "en"))).containsExactly("Portugais", "Portugais 2", "Anglais").inOrder()
    }

    @Test
    fun `a label that says more than the language keeps it, once`() {
        assertThat(
            names(
                track(1, "en", "VO"),
                track(2, "de", "Version originale"),
                track(3, "it", "Italian (Audio description)"),
                track(4, "es", "Spanish (Audio description)").copy(describesVideo = true),
                track(5, "pt", "VO").copy(hearingImpaired = true),
                track(6, "nl", "VOST"),
            ),
        ).containsExactly(
            "Anglais (VO)", "Allemand (VO)", "Italien (audiodescription)", "Espagnol (audiodescription)",
            "Portugais (malentendants, VO)", "Néerlandais",
        ).inOrder()
    }

    @Test
    fun `VO used as a language code is no language`() {
        assertThat(names(track(1, "vo", "Version originale"))).containsExactly("Version originale")
    }
}

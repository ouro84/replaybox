package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PipRulesTest {

    private fun episode(playing: Boolean = true, ended: Boolean = false, resumePrompt: Boolean = false, width: Int = 1280, height: Int = 720) =
        PipRules.episode(playing, ended, resumePrompt, width, height)

    @Test
    fun `leaving the app opens the window only while an Épisode plays`() {
        assertThat(episode().autoEnter).isTrue()
        assertThat(episode(playing = false).autoEnter).isFalse()
        assertThat(episode(ended = true).autoEnter).isFalse()
        assertThat(episode(resumePrompt = true).autoEnter).isFalse()
        assertThat(PipRules.FAILED.autoEnter).isFalse()
    }

    @Test
    fun `a Flux on its way opens it only when the Épisode was playing before`() {
        assertThat(PipRules.resolving(started = false).autoEnter).isFalse()
        assertThat(PipRules.resolving(started = true).autoEnter).isTrue()
        assertThat(PipRules.resolving(started = true).buttons.none { it.enabled }).isTrue()
    }

    @Test
    fun `the buttons are back 10, play or pause, forward 10`() {
        assertThat(episode().buttons.map { it.action }).containsExactly(PipAction.BACK10, PipAction.PAUSE, PipAction.FORWARD10).inOrder()
        assertThat(episode(playing = false).buttons.map { it.action }).containsExactly(PipAction.BACK10, PipAction.PLAY, PipAction.FORWARD10).inOrder()
        assertThat(PipRules.FAILED.buttons.map { it.action }).containsExactly(PipAction.RETRY)
    }

    @Test
    fun `the Direct goes back to live, greyed at live and while a Chaîne is on its way`() {
        val late = PipRules.live(playing = true, behind = true, ready = true, seen = true)
        assertThat(late.buttons.map { it.action }).containsExactly(PipAction.BACK10, PipAction.PAUSE, PipAction.GO_LIVE).inOrder()
        assertThat(late.buttons.all { it.enabled }).isTrue()
        val live = PipRules.live(playing = true, behind = false, ready = true, seen = true)
        assertThat(live.buttons.map { it.enabled }).containsExactly(true, true, false).inOrder()
        val zapping = PipRules.live(playing = true, behind = true, ready = false, seen = true)
        assertThat(zapping.buttons.none { it.enabled }).isTrue()
        assertThat(zapping.autoEnter).isTrue()
    }

    @Test
    fun `leaving the Direct opens the window once it showed an image, never paused`() {
        assertThat(PipRules.live(playing = true, behind = false, ready = false, seen = false).autoEnter).isFalse()
        assertThat(PipRules.live(playing = false, behind = true, ready = true, seen = true).autoEnter).isFalse()
    }

    @Test
    fun `the shape follows the picture, within what Android accepts`() {
        assertThat(PipRules.ratio(1280, 720)).isEqualTo(1280 to 720)
        assertThat(PipRules.ratio(0, 0)).isEqualTo(16 to 9)
        assertThat(PipRules.ratio(3000, 1000)).isEqualTo(239 to 100)
        assertThat(PipRules.ratio(1000, 3000)).isEqualTo(100 to 239)
    }

    @Test
    fun `captions keep 12 dp in the smallest window, and their share in a big one`() {
        assertThat(pipTextShare(0.0533f, 120) * 120).isWithin(0.01f).of(12f)
        assertThat(pipTextShare(0.0533f, 400)).isEqualTo(0.0533f)
        assertThat(pipTextShare(0.0533f, 0)).isEqualTo(0.0533f)
    }
}

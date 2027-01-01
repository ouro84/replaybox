package com.replaybox.app.ui

import androidx.media3.common.PlaybackException
import com.google.common.truth.Truth.assertThat
import com.replaybox.app.ui.PlaybackRecovery.Action.RETRY
import com.replaybox.app.ui.PlaybackRecovery.Action.SHOW_ERROR
import com.replaybox.app.ui.PlaybackRecovery.Action.WAIT
import org.junit.Test

/** Playback errors: one silent new Flux, then the panel, unless 30 s played in between (issue #173). */
class PlaybackRecoveryTest {

    private var now = 1_000_000L
    private val recovery = PlaybackRecovery { now }

    private fun plays(ms: Long) {
        recovery.onPlaying(true)
        now += ms
        recovery.onPlaying(false)
    }

    private fun breaks(at: Long? = 1_000L, paused: Boolean = false) = recovery.onError(at, paused, cut = false)

    private fun cut(at: Long? = 1_000L, paused: Boolean = false) = recovery.onError(at, paused, cut = true)

    @Test
    fun `first error retries silently, the second shows the error`() {
        assertThat(breaks()).isEqualTo(RETRY)
        assertThat(breaks()).isEqualTo(SHOW_ERROR)
        assertThat(breaks()).isEqualTo(SHOW_ERROR)
    }

    @Test
    fun `a Flux that breaks after a moment of playback ends on the panel`() {
        assertThat(breaks()).isEqualTo(RETRY)
        plays(2_000)
        assertThat(breaks()).isEqualTo(SHOW_ERROR)
    }

    @Test
    fun `the error comes before the player says that it stopped`() {
        assertThat(breaks()).isEqualTo(RETRY)
        recovery.onPlaying(true)
        now += 29_000
        assertThat(breaks()).isEqualTo(SHOW_ERROR)
    }

    @Test
    fun `30 s of playback earn a new silent retry, in one go or not`() {
        breaks()
        plays(30_000)
        assertThat(breaks()).isEqualTo(RETRY)
        plays(10_000)
        plays(10_000)
        recovery.onPlaying(true)
        now += 10_000
        assertThat(breaks()).isEqualTo(RETRY)
    }

    @Test
    fun `pauses and stalls are not playback`() {
        breaks()
        plays(15_000)
        now += 600_000
        plays(14_000)
        assertThat(breaks()).isEqualTo(SHOW_ERROR)
    }

    @Test
    fun `Réessayer starts a fresh budget`() {
        breaks()
        breaks()
        recovery.onUserRetry()
        assertThat(breaks()).isEqualTo(RETRY)
    }

    @Test
    fun `the resume position follows the last error, 0 included`() {
        assertThat(recovery.resumeAtMs).isNull()
        breaks(1_800_000L)
        assertThat(recovery.resumeAtMs).isEqualTo(1_800_000L)
        plays(1_000)
        breaks(0L) // « Recommencer » then a failure: back to 0, not 30:00
        assertThat(recovery.resumeAtMs).isEqualTo(0L)
    }

    // ---- During a pause ----

    @Test
    fun `an error during a pause asks for nothing before the resume, from where the viewer is then`() {
        plays(60_000)
        assertThat(breaks(60_000, paused = true)).isEqualTo(WAIT)
        now += 120_000
        assertThat(recovery.onResume(90_000)).isTrue()
        assertThat(recovery.resumeAtMs).isEqualTo(90_000)
        // Once: the next pause and resume are ordinary ones.
        assertThat(recovery.onResume(95_000)).isFalse()
    }

    @Test
    fun `a cut during a pause waits too, whatever fails again meanwhile`() {
        assertThat(cut(paused = true)).isEqualTo(WAIT)
        assertThat(cut(paused = true)).isEqualTo(WAIT)
        assertThat(recovery.onResume(1_000)).isTrue()
        plays(1_000)
        assertThat(breaks()).isEqualTo(RETRY)
    }

    @Test
    fun `an error during a pause counts like another once resumed`() {
        breaks(paused = true)
        recovery.onResume(1_000)
        plays(5_000)
        assertThat(breaks()).isEqualTo(SHOW_ERROR)
    }

    @Test
    fun `a resume with nothing broken is left to the player`() {
        plays(5_000)
        assertThat(recovery.onResume(5_000)).isFalse()
        assertThat(recovery.resumeAtMs).isNull()
    }

    @Test
    fun `an error under the resume prompt leaves the question asked`() {
        assertThat(breaks(at = null, paused = true)).isEqualTo(WAIT)
        assertThat(recovery.resumeAtMs).isNull()
        // « Débuter ».
        assertThat(recovery.onResume(0)).isTrue()
        assertThat(recovery.resumeAtMs).isEqualTo(0)
    }

    @Test
    fun `a media key that plays under the resume prompt does not answer it`() {
        breaks(at = null, paused = true)
        assertThat(recovery.onResume(null)).isTrue()
        assertThat(recovery.resumeAtMs).isNull()
    }

    // ---- Network cuts, until « Connexion perdue » handles them (issue #173, step 2) ----

    @Test
    fun `an unstable network is caught up silently, as long as the video goes on`() {
        repeat(50) {
            assertThat(cut()).isEqualTo(RETRY)
            plays(6_000)
        }
    }

    @Test
    fun `a cut does not count as an error of the Flux`() {
        assertThat(cut()).isEqualTo(RETRY)
        plays(2_000)
        assertThat(breaks()).isEqualTo(RETRY)
        plays(20_000)
        assertThat(cut()).isEqualTo(RETRY)
        // 35 s since the Flux broke: the cut in between did not start them again.
        plays(15_000)
        assertThat(breaks()).isEqualTo(RETRY)
    }

    @Test
    fun `cuts without an image in between show the panel`() {
        assertThat(cut()).isEqualTo(RETRY)
        assertThat(cut()).isEqualTo(SHOW_ERROR)
    }

    @Test
    fun `a server that always hangs up is no unstable network`() {
        repeat(6) {
            assertThat(cut()).isEqualTo(RETRY)
            plays(1_000)
        }
        assertThat(cut()).isEqualTo(SHOW_ERROR)
    }

    // ---- What the new Flux takes over ----

    @Test
    fun `the speed survives a silent retry`() {
        assertThat(recovery.speed).isEqualTo(1f)
        recovery.speed = 1.25f
        breaks()
        assertThat(recovery.speed).isEqualTo(1.25f)
    }

    @Test
    fun `a retry writes into the Profile that was watching`() {
        assertThat(recovery.watcher("lea")).isEqualTo("lea")
        breaks()
        assertThat(recovery.watcher("paul")).isEqualTo("lea")
    }

    // ---- Screen off ----

    private val hiddenCut = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED

    @Test
    fun `with the screen off, a moment of sound does not start the minute of attempts again`() {
        repeat(6) {
            assertThat(recovery.retriesHidden(hiddenCut)).isTrue()
            plays(1_000)
        }
        assertThat(recovery.retriesHidden(hiddenCut)).isFalse()
    }

    @Test
    fun `with the screen off, 30 s of sound start it again`() {
        repeat(6) { recovery.retriesHidden(hiddenCut) }
        plays(30_000)
        assertThat(recovery.retriesHidden(hiddenCut)).isTrue()
    }

    @Test
    fun `back in the app after the attempts, the new Flux is asked silently and earns its own minute`() {
        plays(60_000)
        repeat(7) { recovery.retriesHidden(hiddenCut) }
        assertThat(cut()).isEqualTo(RETRY)
        plays(5_000)
        assertThat(recovery.retriesHidden(hiddenCut)).isTrue()
    }
}

/** A pause writes the Progression (SPEC « Player »), and so does a move made during it. */
class PauseSaveTest {

    private fun saves(playWhenReady: Boolean = false, callSilenced: Boolean = false, resumePrompt: Boolean = false) =
        PauseSave.saves(playWhenReady, callSilenced, resumePrompt)

    @Test
    fun `any pause saves, whoever asked for it`() {
        assertThat(saves()).isTrue()
    }

    @Test
    fun `a call saves too, though the video is still meant to play`() {
        assertThat(saves(playWhenReady = true, callSilenced = true)).isTrue()
    }

    @Test
    fun `a resume, or a move while playing, is left to the 5 s`() {
        assertThat(saves(playWhenReady = true)).isFalse()
    }

    @Test
    fun `nothing is written over the position that the resume prompt offers`() {
        assertThat(saves(resumePrompt = true)).isFalse()
    }
}

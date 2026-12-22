package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The viewer's place in one Flux: start, steps, pause, and where the next Flux starts. */
class LivePlayheadTest {

    private val at = 1_800_000_000_000L
    private val live = 4 * HOUR - 15_000
    private val hours4 = LiveWindow(at, durationMs = 4 * HOUR, defaultPositionMs = live)
    private val minute = LiveWindow(at, durationMs = 63_000, defaultPositionMs = 48_000)

    private fun playing(window: LiveWindow = hours4) = LivePlayhead(LiveStart.Live).apply {
        onWindow(window, nowMs = 0)
        onReady(window, window.defaultPositionMs, nowMs = 0)
    }

    @Test
    fun `the start is applied once, with the first window`() {
        val playhead = LivePlayhead(LiveStart.At(at + HOUR))
        assertThat(playhead.onWindow(hours4, 0)).isEqualTo(HOUR)
        assertThat(playhead.onWindow(hours4, 2_000)).isNull()
        assertThat(LivePlayhead(LiveStart.Live).onWindow(hours4, 0)).isNull()
        assertThat(LivePlayhead(LiveStart.Oldest).onWindow(minute, 0)).isEqualTo(10_000)
    }

    @Test
    fun `a Flux that fails before its manifest gives back what it was asked`() {
        for (start in listOf(LiveStart.At(at + HOUR), LiveStart.Oldest, LiveStart.Live)) {
            assertThat(LivePlayhead(start).startAgain(window = null, positionMs = 0, nowMs = 0)).isEqualTo(start)
        }
    }

    @Test
    fun `the next Flux starts at live, or at the time on screen when late or paused`() {
        val playhead = playing()
        assertThat(playhead.startAgain(hours4, live, 0)).isEqualTo(LiveStart.Live)
        assertThat(playhead.startAgain(hours4, HOUR, 0)).isEqualTo(LiveStart.At(at + HOUR))
        playhead.onPause(hours4, live)
        assertThat(playhead.startAgain(hours4, live, 0)).isEqualTo(LiveStart.At(at + live))
    }

    @Test
    fun `a stall that ends in a failure makes nobody late`() {
        val playhead = playing()
        playhead.onStall(hours4, live, nowMs = 0)
        assertThat(playhead.startAgain(hours4, live, nowMs = 25_000)).isEqualTo(LiveStart.Live)
        // One that ended well has cost its time.
        playhead.onPlaying()
        assertThat(playhead.startAgain(hours4, live, nowMs = 25_000)).isEqualTo(LiveStart.At(at + live))
    }

    @Test
    fun `late before the stall, the next Flux starts at the same time`() {
        val playhead = playing()
        playhead.onStall(hours4, HOUR, nowMs = 0)
        assertThat(playhead.startAgain(hours4, HOUR, nowMs = 25_000)).isEqualTo(LiveStart.At(at + HOUR))
    }

    @Test
    fun `a move or a pause during the stall is the viewer's own delay`() {
        val moved = playing()
        moved.onStall(hours4, live, nowMs = 0)
        val back = moved.back(hours4, live)
        assertThat(moved.startAgain(hours4, back, nowMs = 1_000)).isEqualTo(LiveStart.At(at + back))
        val paused = playing()
        paused.onStall(hours4, live, nowMs = 0)
        paused.onPause(hours4, live)
        paused.onPlay(hours4, live)
        assertThat(paused.startAgain(hours4, live, nowMs = 60_000)).isEqualTo(LiveStart.At(at + live))
    }

    @Test
    fun `out of the window the next Flux starts at the oldest point, unless the viewer was going live`() {
        val playhead = playing(minute)
        assertThat(playhead.startAgain(minute, -5_000, 0, outOfWindow = true)).isEqualTo(LiveStart.Oldest)
        playhead.goLive(minute)
        assertThat(playhead.startAgain(minute, -5_000, 0, outOfWindow = true)).isEqualTo(LiveStart.Live)
    }

    @Test
    fun `« En direct » follows the Flux's own live point, 14 s or 36 s behind the clock`() {
        for (offset in listOf(14_000L, 36_000L)) {
            val window = hours4.copy(defaultPositionMs = 4 * HOUR - offset)
            val playhead = playing(window)
            assertThat(playhead.at(window, 4 * HOUR - offset, 0).behindMs).isEqualTo(0)
            assertThat(playhead.at(window, 4 * HOUR - offset - 10_000, 0).behindMs).isEqualTo(10_000)
        }
    }

    @Test
    fun `+10 s near live goes to live, further away it is a step, at live it is nothing`() {
        val playhead = playing()
        assertThat(playhead.forward(hours4, live, 0)).isNull()
        assertThat(playhead.forward(hours4, live - 10_000, 0)).isEqualTo(live)
        // On its way to live: not late any more.
        assertThat(playhead.at(hours4, live - 10_000, 0).behind).isFalse()
        val late = playing()
        assertThat(late.forward(hours4, HOUR, 0)).isEqualTo(HOUR + 10_000)
    }

    @Test
    fun `a move is a time of the stream, live once it reaches live`() {
        val playhead = playing()
        playhead.onPause(hours4, live)
        assertThat(playhead.movedTo(hours4, playhead.back(hours4, live))).isEqualTo(LiveStart.At(at + live - 10_000))
        // +10 s, all the way back to live.
        assertThat(playhead.movedTo(hours4, playhead.forward(hours4, live - 10_000, 0)!!)).isEqualTo(LiveStart.Live)
        playhead.back(hours4, live)
        assertThat(playhead.movedTo(hours4, playhead.goLive(hours4))).isEqualTo(LiveStart.Live)
        val noClock = minute.copy(startTimeMs = null)
        assertThat(playing(noClock).run { movedTo(noClock, back(noClock, 48_000)) }).isNull()
    }

    @Test
    fun `the first image after « Revenir au direct » is the new reference`() {
        val playhead = playing()
        assertThat(playhead.goLive(hours4)).isEqualTo(live)
        playhead.onReady(hours4, live - 4_000, 0)
        assertThat(playhead.at(hours4, live - 4_000, 0).behindMs).isEqualTo(0)
    }

    @Test
    fun `a pause within the window goes on where it was`() {
        val playhead = playing()
        playhead.onPause(hours4, live)
        // 60 s later the same frame is 60 s nearer the start of the window.
        assertThat(playhead.onPlay(hours4.copy(startTimeMs = at + 60_000), live - 60_000)).isNull()
    }

    @Test
    fun `a pause longer than the window resumes at its oldest point`() {
        val playhead = playing(minute)
        playhead.onPause(minute, 48_000)
        assertThat(playhead.onPlay(minute.copy(startTimeMs = at + 300_000), -252_000)).isEqualTo(10_000)
    }

    @Test
    fun `a paused player moved to live by a dropped period still resumes at the oldest point`() {
        val playhead = playing(minute)
        playhead.onPause(minute, 48_000)
        val later = minute.copy(startTimeMs = at + 300_000)
        assertThat(playhead.at(later, 48_000, 300_000).behind).isTrue()
        assertThat(playhead.onPlay(later, 48_000)).isEqualTo(10_000)
    }

    @Test
    fun `a paused player moved while its frame is still in the window goes back to it`() {
        val playhead = playing()
        playhead.onPause(hours4, HOUR)
        assertThat(playhead.onPlay(hours4.copy(startTimeMs = at + 60_000), live)).isEqualTo(HOUR - 60_000)
    }

    @Test
    fun `a move during a pause is where it resumes`() {
        val playhead = playing()
        playhead.onPause(hours4, live)
        assertThat(playhead.back(hours4, live)).isEqualTo(live - 10_000)
        assertThat(playhead.back(hours4, live - 10_000)).isEqualTo(live - 20_000)
        assertThat(playhead.startAgain(hours4, live - 20_000, 0)).isEqualTo(LiveStart.At(at + live - 20_000))
        assertThat(playhead.onPlay(hours4, live - 20_000)).isNull()
        assertThat(playhead.onPlay(hours4, live - 20_000)).isNull()
    }

    @Test
    fun `without the stream's clock the player's position is all there is`() {
        val noClock = minute.copy(startTimeMs = null)
        val playhead = playing(noClock)
        playhead.onPause(noClock, 48_000)
        assertThat(playhead.onPlay(noClock, -5_000)).isEqualTo(10_000)
        playhead.onPause(noClock, 20_000)
        assertThat(playhead.startAgain(noClock, 20_000, 0)).isEqualTo(LiveStart.Live)
    }

    @Test
    fun `a Flux started paused keeps its first image`() {
        val playhead = LivePlayhead(LiveStart.Live)
        playhead.onPause(null, 0)
        playhead.onWindow(minute, 0)
        playhead.onReady(minute, 48_000, 0)
        assertThat(playhead.onPlay(minute.copy(startTimeMs = at + 300_000), 48_000)).isEqualTo(10_000)
    }

    @Test
    fun `« Recommencer » goes back from where the viewer is, never forward`() {
        val playhead = playing()
        assertThat(playhead.restart(hours4, HOUR, at + 3 * HOUR)).isNull()
        assertThat(playhead.restart(hours4, live, at + 3 * HOUR)).isEqualTo(3 * HOUR)
        assertThat(playhead.at(hours4, 3 * HOUR, 0).behind).isTrue()
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}

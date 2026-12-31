package com.replaybox.app.ui

import android.view.KeyEvent
import com.google.common.truth.Truth.assertThat
import com.replaybox.app.ui.LiveKeys.Action
import com.replaybox.app.ui.LiveKeys.Focus
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import org.junit.Test

/** Keys, touch and control row of the Direct player. */
class LiveKeysTest {

    /** Hidden, controls, row, Options, « Flux indisponible ». */
    private fun actions(keyCode: Int): List<Action> = Focus.values().map { LiveKeys.action(keyCode, it) }

    @Test
    fun `CH+ and CH- change Chaîne whatever is shown`() {
        assertThat(actions(KeyEvent.KEYCODE_CHANNEL_UP).toSet()).containsExactly(Action.NEXT_CHANNEL)
        assertThat(actions(KeyEvent.KEYCODE_CHANNEL_DOWN).toSet()).containsExactly(Action.PREVIOUS_CHANNEL)
    }

    @Test
    fun `Up zaps with nothing shown and on the error panel, navigates otherwise`() {
        assertThat(actions(KeyEvent.KEYCODE_DPAD_UP))
            .containsExactly(Action.NEXT_CHANNEL, Action.SHOW, Action.LEAVE_ROW, Action.NONE, Action.NEXT_CHANNEL).inOrder()
    }

    @Test
    fun `Down zaps with nothing shown and on the error panel, navigates otherwise`() {
        assertThat(actions(KeyEvent.KEYCODE_DPAD_DOWN))
            .containsExactly(Action.PREVIOUS_CHANNEL, Action.ENTER_ROW, Action.NONE, Action.NONE, Action.PREVIOUS_CHANNEL).inOrder()
    }

    @Test
    fun `OK pauses and resumes, once when held, and belongs to the buttons elsewhere`() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)) {
            assertThat(actions(key)).containsExactly(Action.PLAY_PAUSE, Action.PLAY_PAUSE, Action.NONE, Action.NONE, Action.NONE).inOrder()
            assertThat(LiveKeys.action(key, Focus.HIDDEN, repeatCount = 1)).isEqualTo(Action.SWALLOW)
        }
    }

    @Test
    fun `Left and Right seek unless something holds the focus`() {
        assertThat(actions(KeyEvent.KEYCODE_DPAD_LEFT))
            .containsExactly(Action.SEEK_BACK, Action.SEEK_BACK, Action.NONE, Action.NONE, Action.NONE).inOrder()
        assertThat(actions(KeyEvent.KEYCODE_DPAD_RIGHT))
            .containsExactly(Action.SEEK_FORWARD, Action.SEEK_FORWARD, Action.NONE, Action.NONE, Action.NONE).inOrder()
    }

    @Test
    fun `MENU opens Options and CC toggles the subtitles while a Flux plays`() {
        assertThat(actions(KeyEvent.KEYCODE_MENU))
            .containsExactly(Action.OPTIONS, Action.OPTIONS, Action.OPTIONS, Action.OPTIONS, Action.NONE).inOrder()
        assertThat(LiveKeys.action(KeyEvent.KEYCODE_CAPTIONS, Focus.HIDDEN)).isEqualTo(Action.TOGGLE_SUBTITLES)
    }

    @Test
    fun `digits count wherever CH+ does, except in Options`() {
        assertThat(Focus.values().filter(LiveKeys::takesDigits))
            .containsExactly(Focus.HIDDEN, Focus.CONTROLS, Focus.ROW, Focus.ERROR)
    }

    @Test
    fun `Back and the media keys are left alone`() {
        for (key in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            assertThat(actions(key).toSet()).containsExactly(Action.NONE)
        }
    }

    @Test
    fun `what is shown decides the focus state`() {
        assertThat(LiveKeys.focus(controlsVisible = false, optionsOpen = false, focusInRow = true, unavailable = false)).isEqualTo(Focus.HIDDEN)
        assertThat(LiveKeys.focus(controlsVisible = true, optionsOpen = false, focusInRow = false, unavailable = false)).isEqualTo(Focus.CONTROLS)
        assertThat(LiveKeys.focus(controlsVisible = true, optionsOpen = false, focusInRow = true, unavailable = false)).isEqualTo(Focus.ROW)
        assertThat(LiveKeys.focus(controlsVisible = false, optionsOpen = true, focusInRow = false, unavailable = false)).isEqualTo(Focus.PANEL)
        assertThat(LiveKeys.focus(controlsVisible = true, optionsOpen = true, focusInRow = true, unavailable = true)).isEqualTo(Focus.ERROR)
    }

    @Test
    fun `Back leaves « Flux indisponible » at once, and closes one overlay otherwise`() {
        assertThat(Focus.values().map(LiveKeys::back)).containsExactly(
            LiveKeys.Back.LEAVE,
            LiveKeys.Back.HIDE_CONTROLS,
            LiveKeys.Back.HIDE_CONTROLS,
            LiveKeys.Back.CLOSE_OPTIONS,
            LiveKeys.Back.LEAVE,
        ).inOrder()
    }

    @Test
    fun `the banner waits for the first image of its own Chaîne`() {
        // The Chaîne being left has its image, not the one named.
        assertThat(LiveBanner.leaves(settling = true, imageShown = true)).isFalse()
        assertThat(LiveBanner.leaves(settling = false, imageShown = false)).isFalse()
        // Also when paused, zapped away and back within 700 ms.
        assertThat(LiveBanner.leaves(settling = false, imageShown = true)).isTrue()
    }

    @Test
    fun `an unlisted Chaîne still has a name`() {
        assertThat(LiveChannels.unlisted(LiveChannelId("france-2")).name).isEqualTo("France 2")
        assertThat(LiveChannels.unlisted(LiveChannelId("lci")).name).isEqualTo("LCI")
        assertThat(LiveChannels.unlisted(LiveChannelId("lci")).number).isEqualTo(0)
    }

    @Test
    fun `a held key steps at a readable pace, fresh presses always count`() {
        val pace = ZapPace()
        assertThat(pace.accepts(repeatCount = 0, atMs = 1_000)).isTrue()
        assertThat(pace.accepts(repeatCount = 1, atMs = 1_050)).isFalse()
        assertThat(pace.accepts(repeatCount = 5, atMs = 1_300)).isTrue()
        assertThat(pace.accepts(repeatCount = 6, atMs = 1_350)).isFalse()
        assertThat(pace.accepts(repeatCount = 0, atMs = 1_360)).isTrue()
    }

    @Test
    fun `at live the row has neither +10 s nor « Revenir au direct »`() {
        assertThat(LiveRow.controls(behind = false, canRestart = true, hasSubtitles = true, hasOptions = true))
            .containsExactly(LiveControl.BACK10, LiveControl.RESTART, LiveControl.SUBTITLES, LiveControl.OPTIONS).inOrder()
        assertThat(LiveRow.controls(behind = true, canRestart = false, hasSubtitles = false, hasOptions = false))
            .containsExactly(LiveControl.BACK10, LiveControl.FORWARD10, LiveControl.GO_LIVE).inOrder()
    }

    @Test
    fun `focus is lost only when its own button leaves the row`() {
        val row = LiveRow.controls(behind = false, canRestart = false, hasSubtitles = true, hasOptions = true)
        assertThat(LiveRow.focusLost(LiveControl.GO_LIVE, row)).isTrue()
        assertThat(LiveRow.focusLost(LiveControl.OPTIONS, row)).isFalse()
        assertThat(LiveRow.focusLost(null, row)).isFalse()
    }

    private fun swipe(dx: Float = 0f, dy: Float, startY: Float = 500f, edgePx: Float = 60f) =
        LiveTouch.swipe(dx, dy, startY, height = 1000f, minPx = 100f, edgePx = edgePx)

    @Test
    fun `a framed video has no edge to leave to the system bars`() {
        assertThat(swipe(dy = -200f, startY = 990f)).isEqualTo(0)
        assertThat(swipe(dy = -200f, startY = 990f, edgePx = 0f)).isEqualTo(1)
        assertThat(swipe(dy = 200f, startY = 5f, edgePx = 0f)).isEqualTo(-1)
    }

    @Test
    fun `a vertical swipe zaps, up for the next Chaîne`() {
        assertThat(swipe(dy = -200f)).isEqualTo(1)
        assertThat(swipe(dy = 200f)).isEqualTo(-1)
    }

    @Test
    fun `short, slanted and edge swipes do nothing`() {
        assertThat(swipe(dy = -99f)).isEqualTo(0)
        assertThat(swipe(dx = 120f, dy = -200f)).isEqualTo(0)
        assertThat(swipe(dy = 300f, startY = 20f)).isEqualTo(0)
        assertThat(swipe(dy = -300f, startY = 990f)).isEqualTo(0)
    }

    private fun gesture() = LiveGesture(startX = 300f, startY = 500f)

    private fun LiveGesture.step() = step(height = 1000f, minPx = 100f, edgePx = 60f)

    @Test
    fun `one finger up the screen zaps`() {
        val gesture = gesture()
        gesture.move(300f, 400f, fingers = 1, taken = false)
        gesture.move(300f, 250f, fingers = 1, taken = false)
        gesture.move(null, null, fingers = 1, taken = false)
        assertThat(gesture.step()).isEqualTo(1)
    }

    @Test
    fun `a second finger cancels the zap, even when it lands late or leaves first`() {
        val gesture = gesture()
        gesture.move(300f, 400f, fingers = 1, taken = false)
        gesture.move(300f, 350f, fingers = 2, taken = false)
        gesture.move(300f, 250f, fingers = 1, taken = false)
        assertThat(gesture.step()).isEqualTo(0)
    }

    @Test
    fun `a gesture the system took stays taken`() {
        val gesture = gesture()
        gesture.move(300f, 400f, fingers = 1, taken = true)
        gesture.move(300f, 250f, fingers = 1, taken = false)
        assertThat(gesture.step()).isEqualTo(0)
    }
}

/** Window, delay and « Recommencer »: the stream's own clock, never the device's. */
class LiveWindowTest {

    private val at = 1_800_000_000_000L
    private val hours4 = LiveWindow(at, durationMs = 4 * HOUR, defaultPositionMs = 4 * HOUR - 15_000)
    private val live4 = 4 * HOUR - 15_000
    private val minute = LiveWindow(at, durationMs = 63_000, defaultPositionMs = 48_000)

    @Test
    fun `the live point is the manifest's when it is near the end`() {
        assertThat(hours4.livePointMs).isEqualTo(4 * HOUR - 15_000)
        assertThat(hours4.startPosition(LiveStart.Live)).isNull()
        assertThat(minute.startPosition(LiveStart.Live)).isNull()
    }

    @Test
    fun `a wrong device clock never starts on the edge nor far in the past`() {
        val clockAhead = hours4.copy(defaultPositionMs = 4 * HOUR)
        val clockLate = hours4.copy(defaultPositionMs = 4 * HOUR - 600_000)
        assertThat(clockAhead.startPosition(LiveStart.Live)).isEqualTo(4 * HOUR - 15_000)
        assertThat(clockLate.startPosition(LiveStart.Live)).isEqualTo(4 * HOUR - 15_000)
        assertThat(LiveWindow(at, 20_000, 20_000).livePointMs).isEqualTo(10_000)
        // Shorter than any live window seen: still inside it.
        val tiny = LiveWindow(at, 5_000, 1_000)
        assertThat(tiny.startPosition(LiveStart.At(at))).isIn(0L..5_000L)
    }

    @Test
    fun `without a time of its own, the manifest's live point is not believed, even when it looks right`() {
        // Our clock 5 s ahead, right, then 27 s late.
        for (offset in listOf(10_000L, 15_000L, 42_000L)) {
            val window = hours4.copy(defaultPositionMs = 4 * HOUR - offset, ownTime = false)
            assertThat(window.livePointMs).isEqualTo(4 * HOUR - 15_000)
        }
        val late = hours4.copy(defaultPositionMs = 4 * HOUR - 42_000, ownTime = false)
        assertThat(late.startPosition(LiveStart.Live)).isEqualTo(4 * HOUR - 15_000)
    }

    @Test
    fun `an HLS window falls back on its own live offset`() {
        val clockLate = hours4.copy(defaultPositionMs = 4 * HOUR - 600_000, targetOffsetMs = 18_000)
        assertThat(clockLate.livePointMs).isEqualTo(4 * HOUR - 18_000)
    }

    @Test
    fun `the oldest point is a little inside the window`() {
        assertThat(minute.startPosition(LiveStart.Oldest)).isEqualTo(10_000)
    }

    @Test
    fun `-10 s stops at the oldest point`() {
        assertThat(minute.back(48_000, 10_000)).isEqualTo(38_000)
        assertThat(minute.back(15_000, 10_000)).isEqualTo(10_000)
    }

    @Test
    fun `a new Flux finds the time that was on screen`() {
        assertThat(hours4.startPosition(LiveStart.At(at + HOUR))).isEqualTo(HOUR)
        // Out of the window meanwhile: its oldest point.
        assertThat(hours4.startPosition(LiveStart.At(at - HOUR))).isEqualTo(10_000)
        assertThat(hours4.copy(startTimeMs = null).startPosition(LiveStart.At(at))).isNull()
    }

    @Test
    fun `« Recommencer » in a 4 h window reaches the start of the programme`() {
        // TF1, TMC, TFX, TF1 Séries Films and France TV: 4 h.
        assertThat(hours4.restartPosition(at + 3 * HOUR, live4)).isEqualTo(3 * HOUR)
        assertThat(hours4.restartPosition(at - 1, live4)).isNull()
    }

    @Test
    fun `« Recommencer » in a 60 s window goes away with the start`() {
        // LCI, NOVO19, L'Équipe: about 60 s.
        assertThat(minute.restartPosition(at + 30_000, 48_000)).isEqualTo(30_000)
        assertThat(minute.restartPosition(at - 20 * 60_000, 48_000)).isNull()
        // Still listed by the manifest, but the window would overtake it at once.
        assertThat(minute.restartPosition(at + 2_000, 48_000)).isNull()
    }

    @Test
    fun `no « Recommencer » without a known start, a clock, or before the start is on air`() {
        assertThat(hours4.restartPosition(null, live4)).isNull()
        assertThat(hours4.copy(startTimeMs = null).restartPosition(at + HOUR, live4)).isNull()
        assertThat(hours4.restartPosition(at + 4 * HOUR - 5_000, live4)).isNull()
    }

    @Test
    fun `« Recommencer » never jumps forward`() {
        // Rewound to 1 h: the programme that starts at 3 h is ahead.
        assertThat(hours4.restartPosition(at + 3 * HOUR, HOUR)).isNull()
        assertThat(hours4.restartPosition(at + HOUR / 2, HOUR)).isEqualTo(HOUR / 2)
    }

    @Test
    fun `live is not late, whatever the steps of the window`() {
        val lag = LiveLag()
        lag.onWindow(hours4, monotonicMs = 0)
        lag.onLive(hours4, positionMs = 4 * HOUR - 18_000, monotonicMs = 2_000)
        assertThat(lag.behindMs(hours4, 4 * HOUR - 18_000, 2_000)).isEqualTo(0)
        // 8 s of playback, the window has not moved yet: still live.
        assertThat(lag.behindMs(hours4, 4 * HOUR - 10_000, 10_000)).isEqualTo(0)
        // The window moves by 8 s: positions shift, the delay does not.
        val moved = hours4.copy(startTimeMs = at + 8_000)
        lag.onWindow(moved, 10_000)
        assertThat(lag.behindMs(moved, 4 * HOUR - 18_000, 10_000)).isEqualTo(0)
    }

    @Test
    fun `-10 s and a pause make the viewer late`() {
        val lag = LiveLag()
        lag.onLive(hours4, 4 * HOUR - 15_000, monotonicMs = 0)
        assertThat(lag.behindMs(hours4, 4 * HOUR - 25_000, 0)).isEqualTo(10_000)
        assertThat(LiveLag.isBehind(10_000)).isTrue()
        assertThat(LiveLag.isBehind(3_000)).isFalse()
        // Paused for a minute, the window moved on under the same frame.
        val later = hours4.copy(startTimeMs = at + 60_000)
        assertThat(lag.behindMs(later, 4 * HOUR - 75_000, 60_000)).isEqualTo(60_000)
    }

    @Test
    fun `a Flux not started at live measures against the best live point seen`() {
        val lag = LiveLag()
        lag.onWindow(hours4, monotonicMs = 5_000)
        lag.onWindow(hours4.copy(startTimeMs = at + 8_000), monotonicMs = 8_000)
        assertThat(lag.behindMs(hours4.copy(startTimeMs = at + 8_000), HOUR, 8_000)).isEqualTo(3 * HOUR - 15_000)
    }

    @Test
    fun `without a clock in the manifest the delay is the distance to the live point`() {
        val lag = LiveLag()
        val window = hours4.copy(startTimeMs = null)
        lag.onWindow(window, 0)
        lag.onLive(window, 0, 0)
        assertThat(lag.behindMs(window, 4 * HOUR - 45_000, 0)).isEqualTo(30_000)
    }

    private fun programme(title: String, start: Long, end: Long) = LiveProgramme(title, null, start, end, null)

    @Test
    fun `the programme on screen follows the stream's time`() {
        val news = programme("20 Heures", 0, 100_000)
        val film = programme("Film", 100_000, 900_000)
        val seen = LiveProgrammes.add(listOf(news), film)
        assertThat(LiveProgrammes.at(seen, 99_000)).isEqualTo(news)
        assertThat(LiveProgrammes.at(seen, 100_000)).isEqualTo(film)
        assertThat(LiveProgrammes.at(seen, 900_000)).isNull()
        // Entered just as the film starts on the guide: the stream is a few seconds behind it.
        assertThat(LiveProgrammes.at(listOf(film), 85_000)).isEqualTo(film)
        // Rewound to a programme never seen: no name rather than a wrong one.
        assertThat(LiveProgrammes.at(listOf(film.copy(startAt = 500_000)), 100_000)).isNull()
    }

    @Test
    fun `a stream clock days away from the guide is not believed`() {
        val now = 1_798_753_200_000
        val hour = 3_600_000L
        // BFM TV, measured on 2026-12-31.
        assertThat(LiveProgrammes.guideTime(now + 17 * 24 * hour, now)).isNull()
        assertThat(LiveProgrammes.guideTime(now - 17 * 24 * hour, now)).isNull()
        // Four hours back in the window, or a little ahead.
        assertThat(LiveProgrammes.guideTime(now - 4 * hour, now)).isEqualTo(now - 4 * hour)
        assertThat(LiveProgrammes.guideTime(now + 30_000, now)).isEqualTo(now + 30_000)
        assertThat(LiveProgrammes.guideTime(null, now)).isNull()
    }

    @Test
    fun `an updated programme replaces itself`() {
        val film = programme("Film", 100_000, 900_000)
        assertThat(LiveProgrammes.add(listOf(film), film.copy(endAt = 950_000))).containsExactly(film.copy(endAt = 950_000))
    }

    @Test
    fun `the elapsed share stays between 0 and 1`() {
        val film = programme("Film", 100, 300)
        assertThat(LiveProgrammes.ratio(film, 200)).isEqualTo(0.5f)
        assertThat(LiveProgrammes.ratio(film, 0)).isEqualTo(0f)
        assertThat(LiveProgrammes.ratio(film, 400)).isEqualTo(1f)
        assertThat(LiveProgrammes.ratio(film.copy(endAt = 100), 100)).isEqualTo(0f)
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}

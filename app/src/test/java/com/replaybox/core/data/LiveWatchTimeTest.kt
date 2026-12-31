package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import org.junit.Test

class LiveWatchTimeTest {
    private val time = LiveWatchTime()
    private val arte = LiveChannelId("arte")
    private val programme = LiveProgramme("Film", null, startAt = 1_000_000, endAt = 1_100_000, imageUrl = null)

    /** Plays from [from] to [to] seconds after the start, read once a second. */
    private fun play(from: Int, to: Int, profile: String = "anna", channel: LiveChannelId = arte) {
        for (second in from until to) {
            val at = programme.startAt + second * 1_000L
            time.watched(profile, channel, at, at + 1_000)
        }
    }

    private fun ratio(profile: String = "anna", channel: LiveChannelId = arte) = time.ratio(profile, channel, programme)

    @Test
    fun `pieces before and after a zap add up`() {
        play(0, 30)
        play(60, 80)
        assertThat(ratio()).isWithin(1e-9).of(0.5)
    }

    @Test
    fun `a passage seen twice counts once`() {
        play(0, 40)
        play(20, 50)
        play(10, 15)
        assertThat(ratio()).isWithin(1e-9).of(0.5)
    }

    @Test
    fun `a pause, a jump ahead and a step back add nothing`() {
        val at = programme.startAt + 50_000
        time.watched("anna", arte, at, at)
        time.watched("anna", arte, at, at + 10_000)
        time.watched("anna", arte, at, at - 1_000)
        assertThat(ratio()).isEqualTo(0.0)
    }

    @Test
    fun `only what is inside the programme counts`() {
        play(-20, 10)
        play(95, 130)
        assertThat(ratio()).isWithin(1e-9).of(0.15)
    }

    @Test
    fun `each Profile and each Chaîne has its own`() {
        play(0, 80)
        play(0, 10, profile = "foyer")
        assertThat(ratio()).isAtLeast(LiveWatchTime.WATCHED_RATIO)
        assertThat(ratio(profile = "foyer")).isWithin(1e-9).of(0.1)
        assertThat(ratio(channel = LiveChannelId("lci"))).isEqualTo(0.0)
    }

    @Test
    fun `a programme that turns out longer is less watched`() {
        play(0, 80)
        assertThat(time.ratio("anna", arte, programme.copy(endAt = 1_160_000))).isWithin(1e-9).of(0.5)
    }

    @Test
    fun `a guide that moves the programme keeps what was watched of it`() {
        play(0, 80)
        val moved = programme.copy(startAt = programme.startAt + 10_000, endAt = programme.endAt + 10_000)
        assertThat(time.ratio("anna", arte, moved)).isWithin(1e-9).of(0.7)
    }

    @Test
    fun `settled once, by the start or by the Épisode`() {
        val moved = programme.copy(startAt = programme.startAt + 10_000)
        val film = EpisodeId("film")
        assertThat(time.decided("anna", arte, programme, film)).isTrue()
        assertThat(time.decided("anna", arte, programme, null)).isFalse()
        assertThat(time.decided("anna", arte, moved, film)).isFalse()
        assertThat(time.decided("foyer", arte, moved, film)).isTrue()
    }

    @Test
    fun `a programme without a length is never watched`() {
        assertThat(time.ratio("anna", arte, programme.copy(endAt = programme.startAt))).isEqualTo(0.0)
    }
}

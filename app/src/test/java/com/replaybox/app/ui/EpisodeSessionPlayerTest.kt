package com.replaybox.app.ui

import android.content.Context
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class EpisodeSessionPlayerTest {
    @Test
    fun `stop from the notification pauses, and play still works`() {
        val exo = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        try {
            exo.setMediaItem(MediaItem.fromUri("asset:///none.mp4"))
            exo.prepare()
            exo.play()
            val session = EpisodeSessionPlayer(exo)

            session.stop()
            assertThat(exo.playbackState).isEqualTo(Player.STATE_BUFFERING)
            assertThat(exo.playWhenReady).isFalse()

            session.play()
            assertThat(exo.playWhenReady).isTrue()
        } finally {
            exo.release()
        }
    }

    /** What PlayerScreen relies on to ask for a new Flux on resume (PlaybackRecovery.onResume). */
    @Test
    fun `a resume after a failure during the pause is heard, where the viewer moved to`() {
        val exo = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()
        try {
            exo.setMediaItem(MediaItem.fromUri("asset:///none.mp4"))
            exo.prepare()
            // A failed load would wait on Robolectric's clock before it gives up.
            exo.createMessage { _, _ -> throw IllegalStateException("the Flux broke") }.send()
            val deadline = System.nanoTime() + 10_000_000_000
            while (exo.playerError == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertThat(exo.playerError).isNotNull()

            val resumedAt = mutableListOf<Long>()
            exo.addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    resumedAt += exo.currentPosition
                    exo.stop()
                }
            })
            // As the media session does: a failed player is prepared, then played.
            val session = EpisodeSessionPlayer(exo)
            session.seekTo(90_000)
            session.prepare()
            session.play()

            assertThat(resumedAt).containsExactly(90_000L)
            assertThat(exo.playbackState).isEqualTo(Player.STATE_IDLE)
            assertThat(exo.currentPosition).isEqualTo(90_000)
        } finally {
            exo.release()
        }
    }
}

package com.replaybox.app.ui

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
}

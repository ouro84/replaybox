package com.replaybox.app.ui

import android.content.Context
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.StreamType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.Base64

/**
 * TF1 once stopped a Pixel on « Unexpected runtime error » (IndexOutOfBoundsException inside Media3,
 * SPEC « Direct TF1+ »). Media3 reports it like any other error, and the Direct must treat it so.
 */
@RunWith(RobolectricTestRunner::class)
class LivePlaybackErrorTest {

    private val tf1 = LiveChannelId("tf1")

    /** A live playlist without a segment yet: the player waits, nothing goes to the network. */
    private val playlist = "data:application/x-mpegURL;base64," + Base64.getEncoder().encodeToString(
        "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:1\n".toByteArray(),
    )

    private object NoPreferences : PlaybackPreferenceStore {
        override fun load() = PlaybackPreferences()
        override fun save(preferences: PlaybackPreferences) = Unit
    }

    @Test
    fun `a runtime error inside the player resolves a new Flux, silently`() {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        var resolutions = 0
        val model = LivePlayerModel(
            tf1,
            scope,
            resolve = {
                resolutions++
                Stream(playlist, StreamType.HLS)
            },
            next = { id, _ -> LiveChannel(id, "TF1", 1, null, null) },
            elapsed = { 0L },
        )
        model.onNetwork("wifi")
        model.start()
        val first = model.state.value.flux as LiveFlux.Ready
        val errors = mutableListOf<Boolean>()
        val playback = LivePlayback(
            ApplicationProvider.getApplicationContext<Context>(),
            first,
            mobile = false,
            NoPreferences,
            OneOffTracks(),
            startPaused = false,
            clock = { 0L },
            object : LivePlayback.Events {
                override fun onPlaying(request: Int, playing: Boolean) = model.onPlaying(request, playing)
                override fun onFirstFrame(request: Int, channel: LiveChannelId) = Unit
                override fun onError(request: Int, behindWindow: Boolean, at: LiveStart, paused: Boolean, cause: Exception?) {
                    errors += behindWindow
                    model.onError(request, behindWindow, at, paused, cause)
                }
                override fun onMoved(to: LiveStart) = Unit
                override fun onPaused() = Unit
                override fun onResume() = false
            },
        )
        try {
            (playback.player as ExoPlayer)
                .createMessage { _, _ -> throw IndexOutOfBoundsException("index (3743) must be less than size (3741)") }
                .send()
            val deadline = System.nanoTime() + 10_000_000_000
            while (errors.isEmpty() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertThat(errors).containsExactly(false)
            assertThat(resolutions).isEqualTo(2)
            val second = model.state.value.flux as LiveFlux.Ready
            assertThat(second.request).isNotEqualTo(first.request)
            assertThat(second.start).isEqualTo(LiveStart.Live)
        } finally {
            playback.release()
            scope.cancel()
        }
    }
}

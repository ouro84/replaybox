package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import android.app.Activity
import android.os.Looper
import android.view.ViewGroup
import androidx.media3.ui.SubtitleView
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(AndroidJUnit4::class)
class SubtitleStyleTest {

    @Test
    fun `default is large text on a semi-opaque band`() {
        val style = SubtitleStyle()
        assertThat(style.size).isEqualTo(SubtitleSize.LARGE)
        assertThat(style.background).isEqualTo(SubtitleBackground.SEMI)
    }

    @Test
    fun `sizes grow from the Media3 default`() {
        assertThat(SubtitleSize.NORMAL.fraction).isWithin(1e-4f).of(0.0533f)
        assertThat(SubtitleSize.LARGE.fraction).isGreaterThan(SubtitleSize.NORMAL.fraction)
        assertThat(SubtitleSize.XLARGE.fraction).isGreaterThan(SubtitleSize.LARGE.fraction)
    }

    @Test
    fun `outline has no band, the bands use the ground colour`() {
        assertThat(SubtitleStyle(background = SubtitleBackground.OUTLINE).backgroundArgb).isEqualTo(0)
        assertThat(SubtitleStyle(background = SubtitleBackground.OUTLINE).outlined).isTrue()
        val semi = SubtitleStyle(background = SubtitleBackground.SEMI)
        assertThat(semi.outlined).isFalse()
        assertThat(semi.backgroundArgb ushr 24).isEqualTo(0xB3)
        assertThat(semi.backgroundArgb and 0xFFFFFF).isEqualTo(0x0E1013)
        assertThat(SubtitleStyle(background = SubtitleBackground.OPAQUE).backgroundArgb ushr 24).isEqualTo(0xFF)
    }

    @Test
    fun `encode and decode round trip`() {
        for (size in SubtitleSize.values()) for (background in SubtitleBackground.values()) {
            val style = SubtitleStyle(size, background)
            assertThat(SubtitleStyle.decode(style.size.name, style.background.name)).isEqualTo(style)
        }
    }

    /** The height the captions are drawn in, on a 1080p picture. */
    private fun canvasHeight(channelId: String): Int {
        // In a window, as in the player: a view posts nothing before that.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = SubtitleView(activity)
        view.keepAbove(captionInset(channelId))
        activity.setContentView(view, ViewGroup.LayoutParams(1920, 1080))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertThat(view.height).isEqualTo(1080)
        return view.getChildAt(0).height
    }

    @Test
    fun `Arte's cues, placed at 91 percent of the height, stay above the safe edge`() {
        assertThat(canvasHeight("arte")).isEqualTo(1080 - 54)
    }

    @Test
    fun `the captions of the other Chaînes do not move`() {
        for (channel in listOf("tf1", "france-tv", "m6")) assertThat(canvasHeight(channel)).isEqualTo(1080)
    }

    @Test
    fun `unknown or missing stored values fall back to the default`() {
        assertThat(SubtitleStyle.decode(null, null)).isEqualTo(SubtitleStyle())
        assertThat(SubtitleStyle.decode("HUGE", "NEON")).isEqualTo(SubtitleStyle())
        assertThat(SubtitleStyle.decode("NORMAL", null)).isEqualTo(SubtitleStyle(size = SubtitleSize.NORMAL))
    }
}

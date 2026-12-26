package com.replaybox.app.ui

import android.content.pm.ActivityInfo
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.replaybox.app.ui.FullScreen.Hold
import org.junit.Test

class FullScreenTest {

    private val screen = FullScreen()

    @Test
    fun `the button holds landscape, whatever the posture before the phone is turned`() {
        screen.enter()
        assertThat(screen.asked).isTrue()
        // Still upright in the hand, rotation automatic: the button wins.
        screen.onPosture(Posture.UPRIGHT, autoRotate = true)
        assertThat(screen.hold).isEqualTo(Hold.LANDSCAPE)
    }

    @Test
    fun `standing the phone up again leaves it, when the system rotates by itself`() {
        screen.enter()
        screen.onPosture(Posture.SIDEWAYS, autoRotate = true)
        assertThat(screen.asked).isTrue()
        screen.onPosture(Posture.UPRIGHT, autoRotate = true)
        assertThat(screen.hold).isEqualTo(Hold.NONE)
    }

    @Test
    fun `under a rotation lock only Back and the arrow leave it`() {
        screen.enter()
        screen.onPosture(Posture.SIDEWAYS, autoRotate = false)
        screen.onPosture(Posture.UPRIGHT, autoRotate = false)
        assertThat(screen.asked).isTrue()
        screen.leave(autoRotate = false)
        assertThat(screen.hold).isEqualTo(Hold.NONE)
    }

    @Test
    fun `Back with the phone sideways holds it upright until the phone is`() {
        screen.enter()
        screen.onPosture(Posture.SIDEWAYS, autoRotate = true)
        screen.leave(autoRotate = true)
        assertThat(screen.asked).isFalse()
        screen.onPosture(Posture.SIDEWAYS, autoRotate = true)
        assertThat(screen.hold).isEqualTo(Hold.UPRIGHT)
        screen.onPosture(Posture.UPRIGHT, autoRotate = true)
        assertThat(screen.hold).isEqualTo(Hold.NONE)
    }

    @Test
    fun `a rotation locked meanwhile, or the player left, gives the window back`() {
        screen.enter()
        screen.leave(autoRotate = true)
        screen.onPosture(Posture.SIDEWAYS, autoRotate = false)
        assertThat(screen.hold).isEqualTo(Hold.NONE)
        screen.enter()
        screen.reset()
        assertThat(screen.hold).isEqualTo(Hold.NONE)
    }

    @Test
    fun `a second full screen starts over`() {
        screen.enter()
        screen.onPosture(Posture.SIDEWAYS, autoRotate = true)
        screen.leave(autoRotate = true)
        screen.enter()
        screen.onPosture(Posture.UPRIGHT, autoRotate = true)
        assertThat(screen.asked).isTrue()
    }

    @Test
    fun `postures of a phone, then of a tablet`() {
        val phone = mapOf(0 to Posture.UPRIGHT, 25 to Posture.UPRIGHT, 45 to null, 90 to Posture.SIDEWAYS, 135 to null,
            180 to Posture.UPRIGHT, 270 to Posture.SIDEWAYS, 350 to Posture.UPRIGHT, -1 to null)
        for ((degrees, posture) in phone) {
            assertWithMessage("$degrees").that(Posture.of(degrees, naturalUpright = true)).isEqualTo(posture)
        }
        assertThat(Posture.of(0, naturalUpright = false)).isEqualTo(Posture.SIDEWAYS)
        assertThat(Posture.of(90, naturalUpright = false)).isEqualTo(Posture.UPRIGHT)
    }

    @Test
    fun `the box stays in landscape, the rest of mobile follows the system`() {
        val landscape = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        for (hold in Hold.values()) assertThat(ScreenRotation.of(mobile = false, hold = hold)).isEqualTo(landscape)
        assertThat(ScreenRotation.of(mobile = true, hold = Hold.LANDSCAPE)).isEqualTo(landscape)
        assertThat(ScreenRotation.of(mobile = true, hold = Hold.UPRIGHT)).isEqualTo(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT)
        assertThat(ScreenRotation.of(mobile = true, hold = Hold.NONE)).isEqualTo(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
    }

    @Test
    fun `back from the small window follows how the phone is held, but under a rotation lock`() {
        // Never turned sideways: without the window, standing still would keep « Plein écran ».
        val auto = FullScreen().apply { enter(); onPip() }
        auto.onPosture(Posture.UPRIGHT, autoRotate = true)
        assertThat(auto.asked).isFalse()
        val locked = FullScreen().apply { enter(); onPip() }
        locked.onPosture(Posture.UPRIGHT, autoRotate = false)
        assertThat(locked.asked).isTrue()
    }
}

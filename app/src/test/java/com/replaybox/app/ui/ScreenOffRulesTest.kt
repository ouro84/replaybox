package com.replaybox.app.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ScreenOffRulesTest {

    private fun keeps(mobile: Boolean = true, playing: Boolean = true, screenOn: Boolean = false, locked: Boolean = false) =
        ScreenOffRules.keepsSound(mobile, playing, screenOn, locked)

    @Test
    fun `the sound goes on with the screen off, and on the lock screen`() {
        assertThat(keeps(screenOn = false, locked = false)).isTrue()
        assertThat(keeps(screenOn = false, locked = true)).isTrue()
        assertThat(keeps(screenOn = true, locked = true)).isTrue()
    }

    @Test
    fun `Home, another app or the window closed stop it`() {
        assertThat(keeps(screenOn = true, locked = false)).isFalse()
    }

    @Test
    fun `a paused video stays paused, and the box stops as before`() {
        assertThat(keeps(playing = false)).isFalse()
        assertThat(keeps(mobile = false)).isFalse()
    }
}

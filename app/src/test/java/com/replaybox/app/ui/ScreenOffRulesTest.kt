package com.replaybox.app.ui

import androidx.media3.common.PlaybackException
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
    fun `a cut network is tried for a minute, a refusal never again`() {
        val cut = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        assertThat(ScreenOffRules.retries(cut, before = 0)).isTrue()
        assertThat(ScreenOffRules.retries(cut, before = 6)).isFalse()
        assertThat(ScreenOffRules.retries(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, before = 0)).isFalse()
        assertThat(ScreenOffRules.retries(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, before = 0)).isFalse()
    }

    @Test
    fun `a paused video stays paused, and the box stops as before`() {
        assertThat(keeps(playing = false)).isFalse()
        assertThat(keeps(mobile = false)).isFalse()
    }
}

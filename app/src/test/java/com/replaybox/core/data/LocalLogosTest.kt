package com.replaybox.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalLogosTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `a page keeps its last logo across processes, and only a new one is news`() {
        val logos = LocalLogos(context)
        assertThat(logos.of("france-3_bretagne")).isNull()

        assertThat(logos.keep("france-3_bretagne", "https://logo.example/1.png")).isTrue()
        assertThat(logos.keep("france-3_bretagne", "https://logo.example/1.png")).isFalse()
        assertThat(logos.keep("france-3_bretagne", "https://logo.example/2.png")).isTrue()

        assertThat(LocalLogos(context).of("france-3_bretagne")).isEqualTo("https://logo.example/2.png")
        assertThat(logos.of("france-3_corse-viastella")).isNull()
    }

    @Test
    fun `it leaves the stored Chaînes alone`() {
        val store = SharedPrefsLiveChannelStore(context)
        val stored = mapOf("francetv" to listOf(LiveChannel(LiveChannelId("arte"), "Arte", 7, null, null)))
        store.write(stored)

        LocalLogos(context).keep("france-3_bretagne", "https://logo.example/1.png")

        assertThat(store.read()).isEqualTo(stored)
    }
}
